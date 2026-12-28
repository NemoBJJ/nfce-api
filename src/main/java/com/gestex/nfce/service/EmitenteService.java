package com.gestex.nfce.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.gestex.nfce.model.ConfigFiscal;
import com.gestex.nfce.repository.ConfigFiscalRepository;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;
import org.springframework.web.server.ResponseStatusException;

@Service
public class EmitenteService {
    private final JdbcTemplate db;
    private final ConfigFiscalRepository configs;
    private final RestTemplate auth;

    public EmitenteService(JdbcTemplate db, ConfigFiscalRepository configs, RestTemplateBuilder builder) {
        this.db = db;
        this.configs = configs;
        this.auth = builder.setConnectTimeout(Duration.ofSeconds(3)).setReadTimeout(Duration.ofSeconds(8)).build();
    }

    public record Empresa(long id, String nome, String cnpj, boolean admin) {}
    public record Dados(long empresaId, String nomeEmpresa, String cnpj, String razaoSocial,
                        String inscricao, String ibge, String regime, boolean habilitada, boolean configurar,
                        String mensagem) {}
    public record Cadastro(String cnpj, String razaoSocial, String inscricao,
                           String ibge, String regime, String token) {
        @Override public String toString() { return "Cadastro fiscal"; }
    }

    public Empresa sessao(String cookie) {
        if (cookie == null || !cookie.matches("[A-Za-z0-9_.-]{10,4096}")) throw erro(401);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, "GESTEX_AUTH=" + cookie);
        JsonNode user;
        try {
            user = auth.exchange("http://172.17.0.1:8087/api/auth/me", HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class).getBody();
        } catch (HttpClientErrorException ex) {
            throw erro(401);
        } catch (RestClientException ex) {
            throw erro(503);
        }
        if (user == null || !user.path("empresaId").isIntegralNumber()) throw erro(401);
        long id = user.path("empresaId").asLong();
        if (id <= 0 || user.path("usuarioId").asLong() <= 0) throw erro(401);
        // /me fornece o vínculo autenticado. Somente os dados cadastrais desse ID são lidos.
        var rows = db.query("SELECT nome, cnpj FROM gestex_auth.empresas WHERE id=?",
            (r,i) -> new Empresa(id, r.getString(1), doc(r.getString(2)),
                "ADMIN".equals(user.path("role").asText())), id);
        if (rows.size() != 1) throw erro(403);
        return rows.get(0);
    }

    static String doc(String s) {
        return s == null ? "" : s.replaceAll("[./\\s-]", "");
    }

    static boolean valido(String s) {
        if (!s.matches("[0-9]{14}") || s.chars().distinct().count() == 1) return false;
        for (int len = 12; len <= 13; len++) {
            int sum = 0;
            for (int i = 0; i < len; i++) sum += (s.charAt(i)-'0') * ((len-1-i)%8+2);
            if (s.charAt(len)-'0' != (sum%11 < 2 ? 0 : 11-sum%11)) return false;
        }
        return true;
    }

    private static boolean texto(String s, int max) {
        return s != null && !s.isBlank() && s.length() <= max;
    }

    static boolean corresponde(Empresa e, ConfigFiscal f) {
        return f != null && Long.valueOf(e.id()).equals(f.getEmpresaId()) && valido(doc(f.getCnpj()))
            && (e.cnpj().isEmpty() || e.cnpj().equals(doc(f.getCnpj())))
            && java.util.Set.of("HOMOLOG", "HOMOLOGACAO", "HML").contains(
                String.valueOf(f.getAmbiente()).trim().toUpperCase(Locale.ROOT));
    }

    static boolean pronta(Empresa e, ConfigFiscal f) {
        return corresponde(e, f) && texto(f.getTokenFocus(),255);
    }

    public Dados dados(Empresa e) {
        ConfigFiscal f = configs.findByEmpresaId(e.id()).orElse(null);
        boolean ok = pronta(e,f);
        boolean conflito = f != null && !corresponde(e,f);
        boolean editar = !conflito && e.admin();
        String mensagem = ok ? "Homologação" : conflito
            ? "O cadastro fiscal diverge da empresa autenticada ou do ambiente de homologação. Solicite a conferência do vínculo antes de emitir."
            : "Emissão bloqueada. Configure o emitente na Focus NF-e e vincule a credencial de homologação desta empresa.";
        if (!ok && !editar && !conflito) mensagem += " Procure o administrador da empresa.";
        if (conflito) f = null;
        return new Dados(e.id(),e.nome(),f == null ? e.cnpj() : doc(f.getCnpj()),
            null, f == null ? null : f.getIe(), null, null, ok, editar, mensagem);
    }

    public ConfigFiscal exigir(Empresa e, long esperado) {
        if (e.id() != esperado) throw erro(403);
        var f = configs.findByEmpresaId(e.id()).orElseThrow(() -> erro(409));
        if (!pronta(e,f)) throw erro(409);
        return f;
    }

    // Um único processo por API. O saveAndFlush conclui antes de liberar outra configuração.
    public synchronized Dados configurar(Empresa e, long esperado, Cadastro c) {
        if (!e.admin() || e.id() != esperado) throw erro(403);
        String cnpj = doc(c.cnpj());
        if (!valido(cnpj) || !texto(c.token(),255) || !c.token().matches("[A-Za-z0-9_-]{16,255}")
                || (c.inscricao() != null && c.inscricao().length() > 20)) throw erro(400);
        if (!e.cnpj().isEmpty() && !cnpj.equals(e.cnpj())) throw erro(409);
        ConfigFiscal f = configs.findByEmpresaId(e.id()).orElse(null);
        if (f != null && (!corresponde(e,f) || !doc(f.getCnpj()).equals(cnpj))) throw erro(409);
        var conflitos = db.queryForObject(
            "SELECT COUNT(*) FROM (SELECT id FROM gestex_auth.empresas WHERE id<>? AND REGEXP_REPLACE(cnpj,'[^0-9]','')=? "
            + "UNION ALL SELECT empresa_id FROM config_fiscal WHERE empresa_id<>? AND (REGEXP_REPLACE(cnpj,'[^0-9]','')=? OR token_focus=?) "
            + "UNION ALL SELECT empresa_id FROM gestex_nfse.config_fiscal WHERE (empresa_id<>? AND REGEXP_REPLACE(cnpj,'[^0-9]','')=?) "
            + "OR (empresa_id=? AND REGEXP_REPLACE(cnpj,'[^0-9]','')<>?)) v",
            Long.class,e.id(),cnpj,e.id(),cnpj,c.token(),e.id(),cnpj,e.id(),cnpj);
        if (conflitos == null || conflitos != 0) throw erro(409);
        if (f == null) {
            f = new ConfigFiscal();
            f.setEmpresaId(e.id());
            f.setCnpj(cnpj);
            f.setAmbiente("homolog");
            f.setCreatedAt(LocalDateTime.now());
        }
        f.setTokenFocus(c.token());
        f.setIe(c.inscricao());

        configs.saveAndFlush(f);
        return dados(e);
    }

    static ResponseStatusException erro(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
