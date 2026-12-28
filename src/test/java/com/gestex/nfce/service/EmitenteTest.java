package com.gestex.nfce.service;

import com.gestex.nfce.model.ConfigFiscal;
import com.gestex.nfce.repository.ConfigFiscalRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.Optional;

class EmitenteTest {
    private final ConfigFiscalRepository repo = mock(ConfigFiscalRepository.class);
    private final EmitenteService service = new EmitenteService(mock(JdbcTemplate.class), repo, new RestTemplateBuilder());
    private final EmitenteService.Empresa empresa = new EmitenteService.Empresa(9L,"Teste","11222333000181",true);

    @Test void semSessao() {
        assertEquals(401,assertThrows(ResponseStatusException.class, () -> service.sessao(null)).getStatusCode().value());
        verifyNoInteractions(repo);
    }
    @Test void outraEmpresa() {
        assertThrows(ResponseStatusException.class, () -> service.exigir(empresa,1L));
        assertThrows(ResponseStatusException.class, () -> service.configurar(empresa,1L,null));
        verifyNoInteractions(repo);
    }
    @Test void semConfig() {
        assertFalse(service.dados(empresa).habilitada());
        assertThrows(ResponseStatusException.class, () -> service.exigir(empresa,9L));
    }
    @Test void acessoRestrito() {
        var user = new EmitenteService.Empresa(9L,"Teste","",false);
        assertThrows(ResponseStatusException.class, () -> service.configurar(user,9L,null));
        verifyNoInteractions(repo);
    }
    @Test void somenteProprioEmitenteEmHomologacao() {
        var f = new ConfigFiscal();
        f.setEmpresaId(9L);
        f.setCnpj("11.222.333/0001-81");
        f.setAmbiente("HOMOLOGACAO");

        when(repo.findByEmpresaId(9L)).thenReturn(Optional.of(f));
        assertFalse(service.dados(empresa).habilitada());
        f.setTokenFocus("credencial-ficticia");
        assertSame(f,service.exigir(empresa,9L));
        assertFalse(service.dados(empresa).toString().contains("credencial-ficticia"));
        f.setAmbiente("PRODUCAO");
        assertThrows(ResponseStatusException.class, () -> service.exigir(empresa,9L));
        f.setAmbiente("homolog");
        f.setCnpj("04252011000110");
        assertThrows(ResponseStatusException.class, () -> service.exigir(empresa,9L));
        assertFalse(service.dados(empresa).toString().contains(f.getCnpj()));
    }

    @Test void emissaoNaoExigeCredencialAdministrativa() {
        var f = new ConfigFiscal();
        f.setEmpresaId(9L);
        f.setCnpj(empresa.cnpj());
        f.setAmbiente("homolog");
        f.setTokenFocus("somente-servidor");

        when(repo.findByEmpresaId(9L)).thenReturn(Optional.of(f));
        assertSame(f,service.exigir(empresa,9L));
        assertTrue(service.dados(empresa).habilitada());
        assertFalse(service.dados(empresa).toString().contains("somente-servidor"));
    }

    @Test void ausenciaDeHabilitacaoNaoAutorizaEmissao() {
        assertEquals(424,assertThrows(ResponseStatusException.class,
            () -> service.exigir(empresa,9L)).getStatusCode().value());
    }
}
