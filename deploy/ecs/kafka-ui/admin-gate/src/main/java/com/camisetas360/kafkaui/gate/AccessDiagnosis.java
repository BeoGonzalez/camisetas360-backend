package com.camisetas360.kafkaui.gate;

import java.security.Principal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;

/**
 * Decide si una sesion entra a Kafka UI y arma el mensaje de log que explica por que.
 *
 * <p>Los mensajes incluyen el proveedor, el usuario ({@code cognito:username} / {@code preferred_username}), su id
 * ({@code sub} en Cognito, {@code oid} en Entra), {@code iss}, {@code aud}, el claim de roles tal como llego y los
 * nombres (no los valores) del resto de claims, mas la causa probable cuando se deniega. No se registran tokens.
 */
final class AccessDiagnosis {

    static final String COGNITO = "cognito";
    static final String AZURE = "azure";
    private static final int MAX_LENGTH = 300;

    private final String requiredRole;
    private final Map<String, String> roleClaimByRegistration;

    AccessDiagnosis(String requiredRole, Map<String, String> roleClaimByRegistration) {
        this.requiredRole = requiredRole;
        this.roleClaimByRegistration = Map.copyOf(roleClaimByRegistration);
    }

    record Decision(boolean allowed, String message) {
    }

    Decision evaluate(Principal principal) {
        if (!(principal instanceof OAuth2AuthenticationToken token)) {
            return new Decision(false, "Acceso denegado a Kafka UI (403): autenticacion "
                    + principal.getClass().getSimpleName() + " no es OAuth2; solo se admite login con Cognito o Entra ID");
        }
        String registration = token.getAuthorizedClientRegistrationId();
        Map<String, Object> claims = token.getPrincipal().getAttributes();
        String claim = roleClaimByRegistration.get(registration);
        List<String> roles = claim == null ? List.of() : values(claims.get(claim));
        boolean allowed = claim != null && roles.contains(requiredRole);

        StringBuilder message = new StringBuilder(allowed
                ? "Acceso permitido a Kafka UI: "
                : "Acceso denegado a Kafka UI (403): ");
        message.append("proveedor=").append(clean(registration))
                .append(", usuario=").append(clean(first(claims, "cognito:username", "preferred_username", "email")))
                .append(", id=").append(clean(first(claims, AZURE.equals(registration) ? "oid" : "sub", "sub")))
                .append(", iss=").append(clean(claims.get("iss")))
                .append(", aud=").append(clean(claims.get("aud")));
        if (claim != null) {
            message.append(", ").append(claim).append('=')
                    .append(claims.containsKey(claim) ? clean(roles) : "(ausente)");
        }
        if (!allowed) {
            message.append(", claims recibidos=").append(clean(new TreeSet<>(claims.keySet())))
                    .append(". Causa probable: ").append(cause(registration, claim, roles, claims));
        }
        return new Decision(allowed, message.toString());
    }

    private String cause(String registration, String claim, List<String> roles, Map<String, Object> claims) {
        if (claim == null) {
            return "el proveedor '" + clean(registration) + "' no tiene claim de roles configurado en admin-gate"
                    + " (configurados: " + new TreeSet<>(roleClaimByRegistration.keySet())
                    + "); sus usuarios siempre reciben 403";
        }
        String otherCase = roles.stream().filter(requiredRole::equalsIgnoreCase).findFirst().orElse(null);
        if (otherCase != null) {
            return "el claim trae '" + clean(otherCase) + "' pero se exige exactamente '" + requiredRole
                    + "' (distingue mayusculas)";
        }
        String relogin = " Despues de corregirlo el usuario debe cerrar sesion en Kafka UI y volver a entrar:"
                + " los claims se leen solo al iniciar sesion.";
        if (COGNITO.equals(registration)) {
            if (!claims.containsKey(claim)) {
                return "el ID token no trae " + claim + ": el usuario no pertenece a ningun grupo del user pool de"
                        + " 'iss' (revisa que sea el pool correcto). Agregalo con aws cognito-idp"
                        + " admin-add-user-to-group --group-name " + requiredRole + "." + relogin;
            }
            return "el usuario esta en los grupos " + clean(roles) + " pero no en " + requiredRole
                    + " del user pool de 'iss'. Agregalo con aws cognito-idp admin-add-user-to-group --group-name "
                    + requiredRole + "." + relogin;
        }
        if (AZURE.equals(registration)) {
            if (!claims.containsKey(claim)) {
                String groups = claims.containsKey("groups")
                        ? " Entra envia 'groups' (IDs de grupo), que no sirven: hace falta el app role en '" + claim + "'."
                        : "";
                return "el ID token no trae '" + claim + "': el app role " + requiredRole + " no esta asignado al"
                        + " usuario en Enterprise applications > Users and groups de la app 'aud' (un rol asignado en"
                        + " otra app registration, como la del backend, no aparece aqui; asignar por grupo requiere"
                        + " Entra ID P1/P2; el Value del rol debe ser exactamente " + requiredRole + ")." + groups
                        + relogin;
            }
            return "trae los app roles " + clean(roles) + " pero no " + requiredRole + ": asigna " + requiredRole
                    + " al usuario en la app 'aud'." + relogin;
        }
        return "el claim " + claim + " no incluye " + requiredRole + "." + relogin;
    }

    /** Explica un {@code ?error=} que el proveedor devolvio al callback OAuth2. */
    static String idpErrorHint(String error, String description) {
        String text = description == null ? "" : description;
        if (text.contains("AADSTS50105")) {
            return "el usuario no esta asignado a la app de Kafka UI en Entra (Enterprise applications > Users and"
                    + " groups): asignale el app role ADMIN";
        }
        if (text.contains("AADSTS700016")) {
            return "la app KAFKA_UI_ENTRA_CLIENT_ID no existe en el tenant ENTRA_TENANT_ID";
        }
        if (text.contains("AADSTS50011")) {
            return "el redirect URI no esta registrado en la app de Entra: debe ser KAFKA_UI_BASE_URL"
                    + " + /login/oauth2/code/azure";
        }
        if (text.contains("AADSTS65001")) {
            return "falta el consentimiento de la app en Entra (Grant admin consent)";
        }
        if (text.contains("PreTokenGeneration") || text.contains("PreAuthentication")) {
            return "un trigger Lambda del user pool de Cognito rechazo el login";
        }
        if ("access_denied".equals(error)) {
            return "el usuario cancelo el login o el proveedor le nego el acceso";
        }
        return "revisa el cliente OAuth2 en el proveedor (client id, redirect URI, scopes)";
    }

    static List<String> values(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(String::valueOf).toList();
        }
        return List.of(String.valueOf(value));
    }

    private static Object first(Map<String, Object> claims, String... names) {
        for (String name : names) {
            if (claims.get(name) != null) {
                return claims.get(name);
            }
        }
        return null;
    }

    /** Evita inyeccion de lineas en el log y recorta valores largos. */
    static String clean(Object value) {
        if (value == null) {
            return "-";
        }
        String text = String.valueOf(value).replaceAll("[\\r\\n\\t]", "_");
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) + "..." : text;
    }
}
