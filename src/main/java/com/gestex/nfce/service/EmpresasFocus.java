package com.gestex.nfce.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.*;
import org.springframework.web.client.*;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

import static com.gestex.nfce.service.EmitenteService.*;

// O cadastro é centralizado na conta GesteX. Nenhuma chamada de emissão passa por este cliente.
final class EmpresasFocus {
    private static final String URL = "https://api.focusnfe.com.br/v2/empresas";
    private final RestTemplate http;

    EmpresasFocus(RestTemplate http) { this.http = http; }

    static String master() {
        String env = System.getenv("FOCUS_MASTER_TOKEN");
        if (env != null && !env.isBlank()) return env.trim();
        try { return Files.readString(Path.of("/run/secrets/focus-master")).trim(); }
        catch (IOException ex) { return ""; }
    }

    private JsonNode enviar(String caminho, HttpMethod metodo, Map<String,Object> body, String master) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBasicAuth(master, "");
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (body != null) headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            JsonNode result = http.exchange(URL+caminho, metodo,
                new HttpEntity<>(body,headers),JsonNode.class).getBody();
            if (result == null) throw erro(502);
            return result;
        } catch (HttpStatusCodeException ex) {
            // A resposta do provedor pode conter credenciais ou dados do certificado.
            throw erro(switch(ex.getStatusCode().value()) {
                case 400,422 -> 422;
                case 409 -> 409;
                case 401,403,429 -> 503;
                default -> 502;
            });
        } catch (RestClientException ex) {
            throw erro(502);
        }
    }

    private static String credencial(JsonNode empresa, String cnpj, String master) {
        String token = empresa.path("token_homologacao").asText("");
        if (!cnpj.equals(doc(empresa.path("cnpj").asText(""))) || token.isBlank()
                || token.length()>255 || token.equals(master)) throw erro(502);
        return token;
    }

    String cadastrar(Cadastro c, String cnpj, String anterior, String master) {
        if (master.isBlank()) throw erro(503);
        Map<String,Object> body = new LinkedHashMap<>();
        body.put("habilita_nfce", true);
        if (c.inscricao()!=null && !c.inscricao().isBlank())
            body.put("inscricao_estadual",c.inscricao());
        if (c.csc()!=null && !c.csc().isBlank()) {
            if (c.idCsc()==null || !c.idCsc().matches("[0-9]{1,6}") || c.csc().length()>255) throw erro(400);
            body.put("csc_nfce_homologacao",c.csc());
            body.put("id_token_nfce_homologacao",c.idCsc());
        }
        if (anterior != null && !anterior.isBlank()) {
            // Apenas o vínculo interno já comprovado permite ativar o outro modelo.
            var lista = enviar("?cnpj="+cnpj,HttpMethod.GET,null,master);
            if (!lista.isArray() || lista.size()!=1) throw erro(409);
            var existente = lista.get(0);
            if (!anterior.equals(credencial(existente,cnpj,master))) throw erro(409);
            String id = existente.path("id").asText("");
            if (!id.matches("[0-9]+")) throw erro(409);
            var salvo = enviar("/"+id,HttpMethod.PUT,body,master);
            if (!anterior.equals(credencial(salvo,cnpj,master))) throw erro(409);
            return anterior;
        }

        if (c.certificado()==null || c.certificado().isBlank() || c.certificado().length()>700000
                || c.senha()==null || c.senha().isEmpty() || c.senha().length()>255) throw erro(400);
        try { Base64.getDecoder().decode(c.certificado()); }
        catch (IllegalArgumentException ex) { throw erro(400); }
        body.put("nome",c.razaoSocial().trim());
        body.put("cnpj",cnpj);
        body.put("regime_tributario",Integer.parseInt(c.regimeFiscal()));
        body.put("logradouro",c.logradouro());
        body.put("numero",c.numero());
        body.put("municipio",c.municipio());
        body.put("bairro",c.bairro());
        body.put("cep",c.cep());
        body.put("uf",c.uf());
        body.put("email",c.email());
        body.put("habilita_nfe",false);
        body.put("habilita_nfse",false);
        body.put("habilita_nfsen_producao",false);
        body.put("certificado_especifico",true);
        body.put("arquivo_certificado_base64",c.certificado());
        body.put("senha_certificado",c.senha());
        // Nunca recuperar credenciais por CNPJ após um conflito ou erro de criação.
        return credencial(enviar("",HttpMethod.POST,body,master),cnpj,master);
    }
}
