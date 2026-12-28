package com.gestex.nfce.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.http.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.junit.jupiter.api.Assertions.*;

class EmpresasFocusTest {
    final RestTemplate http = new RestTemplate();
    final MockRestServiceServer mock = MockRestServiceServer.bindTo(http).build();
    final EmpresasFocus api = new EmpresasFocus(http);
    final String doc = "11222333000181";
    final String url = "https://api.focusnfe.com.br/v2/empresas";
    final String resposta = "{\"id\":21,\"cnpj\":\""+doc+"\",\"token_homologacao\":\"teste-hml\",\"token_producao\":\"teste-prod\"}";
    final EmitenteService.Cadastro dados = new EmitenteService.Cadastro(doc,"Teste","123","2408102","1","3",
        "Rua","1","Bairro","59000000","Natal","RN","a@example.org","YWJj","senha-teste",null,null);

    @Test void criaSemEmitir() {
        mock.expect(requestTo(url)).andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization","Basic dGVzdGU6"))
            .andExpect(jsonPath("$.cnpj").value(doc))
            .andExpect(jsonPath("$.habilita_nfce").value(true))
            .andExpect(jsonPath("$.certificado_especifico").value(true))
            .andRespond(withSuccess(resposta,MediaType.APPLICATION_JSON));
        assertEquals("teste-hml",api.cadastrar(dados,doc,null,"teste"));
        mock.verify();
    }

    @Test void naoAceitaOutroDocumento() {
        mock.expect(requestTo(url)).andRespond(withSuccess(resposta.replace(doc,"04252011000110"),MediaType.APPLICATION_JSON));
        assertThrows(ResponseStatusException.class,()->api.cadastrar(dados,doc,null,"teste"));
        mock.verify();
    }

    @Test void certificadoRecusado() {
        mock.expect(requestTo(url)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY).body("senha-teste"));
        var ex=assertThrows(ResponseStatusException.class,()->api.cadastrar(dados,doc,null,"teste"));
        assertEquals(422,ex.getStatusCode().value());
        assertFalse(ex.getMessage().contains("senha-teste"));
        mock.verify();
    }

    @Test void bloqueiaVinculoIncorreto() {
        mock.expect(requestTo(url+"?cnpj="+doc)).andRespond(withSuccess("["+resposta+"]",MediaType.APPLICATION_JSON));
        assertThrows(ResponseStatusException.class,()->api.cadastrar(dados,doc,"outra","teste"));
        mock.verify();
    }

    @Test void ativaOutroModeloApenasComVinculo() {
        mock.expect(requestTo(url+"?cnpj="+doc)).andRespond(withSuccess("["+resposta+"]",MediaType.APPLICATION_JSON));
        mock.expect(requestTo(url+"/21")).andExpect(method(HttpMethod.PUT))
            .andExpect(jsonPath("$.arquivo_certificado_base64").doesNotExist())
            .andRespond(withSuccess(resposta,MediaType.APPLICATION_JSON));
        assertEquals("teste-hml",api.cadastrar(dados,doc,"teste-hml","teste"));
        mock.verify();
    }

    @Test void semMaster() {
        assertEquals(503,assertThrows(ResponseStatusException.class,()->api.cadastrar(dados,doc,null,"")).getStatusCode().value());
        mock.verify();
    }
}
