package com.gestex.nfce.controller;

import com.gestex.nfce.model.NfceRequest;
import com.gestex.nfce.model.NfceResponse;
import com.gestex.nfce.service.EmitenteService;
import com.gestex.nfce.service.NfceService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/nfce")
public class NfceController {
    private final NfceService nfceService;
    private final EmitenteService emitentes;

    public NfceController(NfceService service, EmitenteService emitentes) {
        this.nfceService = service;
        this.emitentes = emitentes;
    }

    @ExceptionHandler(org.springframework.web.client.HttpClientErrorException.class)
    public ResponseEntity<Void> falhaProvedor(org.springframework.web.client.HttpClientErrorException ex) {
        // Não expor respostas ou credenciais do provedor ao navegador.
        int status = ex.getStatusCode().value();
        return ResponseEntity.status(status == 401 || status == 403 ? 424 : 502).build();
    }

    @GetMapping("/emitente")
    public ResponseEntity<EmitenteService.Dados> emitente(
            @CookieValue(name="GESTEX_AUTH", required=false) String cookie) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(emitentes.dados(emitentes.sessao(cookie)));
    }

    @PostMapping(value="/configuracao", consumes="application/json")
    public EmitenteService.Dados configurar(
            @CookieValue(name="GESTEX_AUTH", required=false) String cookie,
            @RequestHeader("X-Empresa-Id") long esperado, @RequestBody EmitenteService.Cadastro dados) {
        return emitentes.configurar(emitentes.sessao(cookie), esperado, dados);
    }

    @PostMapping(value="/emitir/{empresaId}", consumes="application/json")
    public NfceResponse emitirNota(
            @CookieValue(name="GESTEX_AUTH", required=false) String cookie,
            @PathVariable("empresaId") long esperado,
            @RequestHeader("X-Emitente") String cnpj,
            @RequestBody NfceRequest request) throws Exception {
        var config = emitentes.exigir(emitentes.sessao(cookie), esperado);
        if (!cnpj.equals(config.getCnpj().replaceAll("[^0-9]",""))
            || (request.getCnpjEmitente() != null && !cnpj.equals(request.getCnpjEmitente())))
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT);
        return nfceService.emitirNota(config, request);
    }

    @GetMapping("/ping")
    public String ping() { return "pong"; }
}
