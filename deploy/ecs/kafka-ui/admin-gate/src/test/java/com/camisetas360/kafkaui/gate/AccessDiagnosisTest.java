package com.camisetas360.kafkaui.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

class AccessDiagnosisTest {

    private final AccessDiagnosis diagnosis = new AccessDiagnosis("ADMIN",
            Map.of("cognito", "cognito:groups", "azure", "roles"));

    @Test
    void cognitoAdminPermitidoIncluyeIdentidad() {
        var decision = diagnosis.evaluate(oauth("cognito", Map.of(
                "cognito:username", "admin-user",
                "sub", "sub-123",
                "iss", "https://cognito-idp.us-east-1.amazonaws.com/pool",
                "aud", "client-1",
                "cognito:groups", List.of("ADMIN", "CUSTOMER"))));

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.message())
                .contains("Acceso permitido a Kafka UI")
                .contains("proveedor=cognito")
                .contains("usuario=admin-user")
                .contains("id=sub-123")
                .contains("iss=https://cognito-idp.us-east-1.amazonaws.com/pool")
                .contains("cognito:groups=[ADMIN, CUSTOMER]")
                .doesNotContain("Causa probable");
    }

    @Test
    void cognitoSinGruposDaCausaConComandoAws() {
        var decision = diagnosis.evaluate(oauth("cognito", Map.of(
                "cognito:username", "u1", "sub", "s1", "iss", "iss-1", "aud", "a1")));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("Acceso denegado a Kafka UI (403)")
                .contains("cognito:groups=(ausente)")
                .contains("no pertenece a ningun grupo")
                .contains("admin-add-user-to-group --group-name ADMIN")
                .contains("cerrar sesion en Kafka UI");
    }

    @Test
    void cognitoConGrupoEquivocadoMuestraGruposRecibidos() {
        var decision = diagnosis.evaluate(oauth("cognito", Map.of(
                "cognito:username", "u1", "sub", "s1", "iss", "iss-1", "aud", "a1",
                "cognito:groups", List.of("CUSTOMER"))));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("esta en los grupos [CUSTOMER]")
                .contains("pero no en ADMIN")
                .contains("pool de 'iss'");
    }

    @Test
    void cognitoConAdminEnMinusculasDetectaCaseMismatch() {
        var decision = diagnosis.evaluate(oauth("cognito", Map.of(
                "cognito:username", "u1", "sub", "s1", "iss", "iss-1", "aud", "a1",
                "cognito:groups", List.of("admin"))));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("trae 'admin' pero se exige exactamente 'ADMIN'")
                .contains("distingue mayusculas");
    }

    @Test
    void entraAdminPermitidoUsaOidYPreferredUsername() {
        var decision = diagnosis.evaluate(oauth("azure", Map.of(
                "preferred_username", "benja@tenant.onmicrosoft.com",
                "oid", "oid-999",
                "sub", "pairwise-sub",
                "iss", "https://login.microsoftonline.com/tenant/v2.0",
                "aud", "app-kafka-ui",
                "roles", List.of("ADMIN"))));

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.message())
                .contains("proveedor=azure")
                .contains("usuario=benja@tenant.onmicrosoft.com")
                .contains("id=oid-999")
                .contains("roles=[ADMIN]");
    }

    @Test
    void entraSinClaimRolesDaCausaDeAppRole() {
        var decision = diagnosis.evaluate(oauth("azure", Map.of(
                "preferred_username", "u@t.com", "oid", "oid-1", "iss", "iss", "aud", "app-1")));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("roles=(ausente)")
                .contains("app role ADMIN no esta asignado")
                .contains("Enterprise applications > Users and groups")
                .contains("Value del rol debe ser exactamente ADMIN");
    }

    @Test
    void entraConGroupsPeroSinRolesAclaraQueGroupsNoSirve() {
        var decision = diagnosis.evaluate(oauth("azure", Map.of(
                "preferred_username", "u@t.com", "oid", "oid-1", "iss", "iss", "aud", "app-1",
                "groups", List.of("group-guid-1"))));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("Entra envia 'groups' (IDs de grupo), que no sirven")
                .contains("hace falta el app role en 'roles'");
    }

    @Test
    void entraConRolEquivocadoMuestraRolesRecibidos() {
        var decision = diagnosis.evaluate(oauth("azure", Map.of(
                "preferred_username", "u@t.com", "oid", "oid-1", "iss", "iss", "aud", "app-1",
                "roles", List.of("CUSTOMER"))));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("trae los app roles [CUSTOMER] pero no ADMIN")
                .contains("asigna ADMIN al usuario en la app 'aud'");
    }

    @Test
    void proveedorDesconocidoEsDenegadoConCausa() {
        var decision = diagnosis.evaluate(oauth("github", Map.of(
                "preferred_username", "u", "sub", "s", "iss", "iss", "aud", "aud",
                "roles", List.of("ADMIN"))));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("proveedor=github")
                .contains("no tiene claim de roles configurado")
                .contains("configurados: [azure, cognito]");
    }

    @Test
    void autenticacionNoOAuthEsDenegada() {
        Principal basic = new UsernamePasswordAuthenticationToken("u", "p", AuthorityUtils.createAuthorityList("ROLE_ADMIN"));

        var decision = diagnosis.evaluate(basic);

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .contains("no es OAuth2")
                .contains("solo se admite login con Cognito o Entra ID");
    }

    @Test
    void valorEscalarDeRolSeAcepta() {
        var decision = diagnosis.evaluate(oauth("azure", Map.of(
                "preferred_username", "u@t.com", "oid", "oid-1", "iss", "iss", "aud", "app-1",
                "roles", "ADMIN")));

        assertThat(decision.allowed()).isTrue();
    }

    @Test
    void limpiaSaltosDeLineaYTruncaValoresLargos() {
        String largo = "x".repeat(350) + "\ninyectado";
        var decision = diagnosis.evaluate(oauth("cognito", Map.of(
                "cognito:username", largo,
                "sub", "s", "iss", "iss", "aud", "aud",
                "cognito:groups", List.of("CUSTOMER"))));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message())
                .doesNotContain("\n")
                .contains("...")
                .doesNotContain("inyectado");
    }

    @ParameterizedTest
    @CsvSource({
            "access_denied,'',el usuario cancelo el login o el proveedor le nego el acceso",
            "login_required,AADSTS50105: user is not assigned,el usuario no esta asignado a la app de Kafka UI en Entra",
            "login_required,AADSTS700016: Application not found,la app KAFKA_UI_ENTRA_CLIENT_ID no existe en el tenant ENTRA_TENANT_ID",
            "login_required,AADSTS50011: Reply URL mismatch,el redirect URI no esta registrado en la app de Entra",
            "login_required,AADSTS65001: consent required,falta el consentimiento de la app en Entra",
            "server_error,PreTokenGeneration failed,un trigger Lambda del user pool de Cognito rechazo el login",
            "server_error,PreAuthentication denied,un trigger Lambda del user pool de Cognito rechazo el login",
            "invalid_client,'',revisa el cliente OAuth2 en el proveedor"
    })
    void idpErrorHintCubreErroresConocidos(String error, String description, String esperado) {
        assertThat(AccessDiagnosis.idpErrorHint(error, description)).contains(esperado);
    }

    @Test
    void idpErrorHintAceptaDescripcionNula() {
        assertThat(AccessDiagnosis.idpErrorHint("unknown", null))
                .contains("revisa el cliente OAuth2 en el proveedor");
    }

    @Test
    void valuesManejaNullColeccionYEscalar() {
        assertThat(AccessDiagnosis.values(null)).isEmpty();
        assertThat(AccessDiagnosis.values(List.of("A", "B"))).containsExactly("A", "B");
        assertThat(AccessDiagnosis.values("ADMIN")).containsExactly("ADMIN");
    }

    private static OAuth2AuthenticationToken oauth(String registration, Map<String, Object> claims) {
        var builder = OidcIdToken.withTokenValue("id-token").subject("sub-1")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        claims.forEach(builder::claim);
        var user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("OIDC_USER"), builder.build());
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), registration);
    }
}
