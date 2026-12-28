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
    private final EmpresasFocus empresas;

    public EmitenteService(JdbcTemplate db, ConfigFiscalRepository configs, RestTemplateBuilder builder) {
        this.db = db;
        this.configs = configs;
        this.empresas = new EmpresasFocus(builder.setConnectTimeout(Duration.ofSeconds(6))
            .setReadTimeout(Duration.ofSeconds(45)).build());
        this.auth = builder.setConnectTimeout(Duration.ofSeconds(3)).setReadTimeout(Duration.ofSeconds(8)).build();
    }

    public record Empresa(long id, String nome, String cnpj, boolean admin) {}
    public record Dados(long empresaId, String nomeEmpresa, String cnpj, String razaoSocial,
                        String inscricao, String ibge, String regime, boolean habilitada, boolean configurar, boolean vinculado, boolean disponivel,
                        String mensagem) {}
    public record Cadastro(String cnpj, String razaoSocial, String inscricao,
                           String ibge, String regime, String regimeFiscal, String logradouro, String numero,
                           String bairro, String cep, String municipio, String uf, String email,
                           String certificado, String senha, String csc, String idCsc) {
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

    private String vinculo(Empresa e, String cnpj) {
        var tokens = db.queryForList("SELECT token_homologacao FROM gestex_nfse.config_fiscal "
            + "WHERE empresa_id=? AND REGEXP_REPLACE(cnpj,'[^0-9]','')=? "
            + "AND UPPER(ambiente) IN ('HOMOLOG','HOMOLOGACAO','HML')",String.class,e.id(),cnpj);
        if (tokens.size()>1) throw erro(409);
        return tokens.isEmpty() ? null : tokens.get(0);
    }

    public Dados dados(Empresa e) {
        ConfigFiscal f = configs.findByEmpresaId(e.id()).orElse(null);
        boolean ok = pronta(e,f);
        boolean conflito = f != null && !corresponde(e,f);
        boolean editar = !conflito && e.admin() && !ok;
        boolean local = corresponde(e,f) && texto(f.getTokenFocus(),255);
        boolean disponivel = local || !EmpresasFocus.master().isBlank();
        String documento = f == null || conflito ? e.cnpj() : doc(f.getCnpj());
        if (editar && documento.isEmpty()) {
            var docs = db.queryForList("SELECT cnpj FROM gestex_nfse.config_fiscal WHERE empresa_id=?", String.class, e.id());
            if (docs.size()==1) documento = doc(docs.get(0));
        }
        boolean vinculado = local || (editar && valido(documento) && texto(vinculo(e,documento),255));
        String mensagem = ok ? "Homologação" : conflito
            ? "O emitente não corresponde à empresa ou ao ambiente atual. Solicite a revisão ao suporte do GesteX."
            : "Confira os dados do emitente para habilitar a emissão.";
        if (editar && !disponivel) mensagem = "Este CNPJ precisa de habilitação para emitir. Solicite a ativação ao suporte do GesteX.";
        if (!ok && !editar && !conflito) mensagem += " Procure o administrador da empresa.";
        if (conflito) f = null;
        return new Dados(e.id(),e.nome(),documento,
            null, f == null ? null : f.getIe(), null, null, ok, editar, vinculado, disponivel, mensagem);
    }

    public ConfigFiscal exigir(Empresa e, long esperado) {
        if (e.id() != esperado) throw erro(403);
        var f = configs.findByEmpresaId(e.id()).orElseThrow(() -> erro(424));
        if (!corresponde(e,f)) throw erro(409);
        if (!pronta(e,f)) throw erro(424);
        return f;
    }

    // Um único processo por API. O saveAndFlush conclui antes de liberar outra configuração.
    public synchronized Dados configurar(Empresa e, long esperado, Cadastro c) {
        if (!e.admin() || e.id() != esperado) throw erro(403);
        String cnpj = doc(c.cnpj());
        if (!valido(cnpj)
                || (c.inscricao() != null && c.inscricao().length() > 20)) throw erro(400);
        if (!e.cnpj().isEmpty() && !cnpj.equals(e.cnpj())) throw erro(409);
        ConfigFiscal f = configs.findByEmpresaId(e.id()).orElse(null);
        if (f != null && (!corresponde(e,f) || !doc(f.getCnpj()).equals(cnpj))) throw erro(409);
        if (pronta(e,f)) throw erro(409);
        String local = f == null ? null : f.getTokenFocus();
        String anterior = texto(local,255) ? local : vinculo(e,cnpj);
        if (!texto(anterior,255) && (!texto(c.razaoSocial(),200) || !texto(c.regimeFiscal(),1)
                || !c.regimeFiscal().matches("[1234]") || !texto(c.logradouro(),150) || !texto(c.numero(),60)
                || !texto(c.bairro(),100) || !texto(c.municipio(),100) || !texto(c.uf(),2)
                || !c.uf().matches("[A-Z]{2}") || !texto(c.cep(),8) || !c.cep().matches("[0-9]{8}")
                || !texto(c.email(),200) || !c.email().contains("@"))) throw erro(400);
        var conflitos = db.queryForObject(
            "SELECT COUNT(*) FROM (SELECT id FROM gestex_auth.empresas WHERE id<>? AND REGEXP_REPLACE(cnpj,'[^0-9]','')=? "
            + "UNION ALL SELECT empresa_id FROM config_fiscal WHERE empresa_id<>? AND REGEXP_REPLACE(cnpj,'[^0-9]','')=? "
            + "UNION ALL SELECT empresa_id FROM gestex_nfse.config_fiscal WHERE (empresa_id<>? AND REGEXP_REPLACE(cnpj,'[^0-9]','')=?) "
            + "OR (empresa_id=? AND REGEXP_REPLACE(cnpj,'[^0-9]','')<>?)) v",
            Long.class,e.id(),cnpj,e.id(),cnpj,e.id(),cnpj,e.id(),cnpj);
        if (conflitos == null || conflitos != 0) throw erro(409);
        // A configuração incompleta do próprio modelo já pode ter uma credencial válida.
        // Uma credencial de outro modelo nunca habilita emissão por si só.
        String credencial;
        if (texto(local,255)) {
            credencial = local;
        } else {
            String master = EmpresasFocus.master();
            if (master.isBlank()) throw erro(424);
            credencial = empresas.cadastrar(c,cnpj,anterior,master);
        }
        if (f == null) {
            f = new ConfigFiscal();
            f.setEmpresaId(e.id());
            f.setCnpj(cnpj);
            f.setAmbiente("homolog");
            f.setCreatedAt(LocalDateTime.now());
        }
        f.setTokenFocus(credencial);
        f.setIe(c.inscricao());

        configs.saveAndFlush(f);
        return dados(e);
    }

    static ResponseStatusException erro(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
