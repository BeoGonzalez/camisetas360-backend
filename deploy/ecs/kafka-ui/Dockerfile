# UI for Apache Kafka (provectuslabs/kafka-ui) con login OAuth2 (Cognito y, opcionalmente, Entra ID) y
# acceso SOLO para cuentas ADMIN. La construye y publica deploy/aws/04-kafka-ui.sh con la etiqueta
# cfg-<hash de esta carpeta>.
#
# El RBAC de la UI (kafka-ui.yml) deja iniciar sesion a cualquier cuenta y solo le oculta los clusters.
# admin-gate/ agrega un filtro que responde 403 a toda sesion sin el grupo/app role ADMIN, asi que
# CUSTOMER y CATALOG_MANAGER no pueden entrar.

# Las versiones de Spring de admin-gate/pom.xml coinciden con las de la imagen (Boot 3.1.3, Java 17).
FROM maven:3.9.9-eclipse-temurin-17 AS admin-gate
WORKDIR /build
COPY admin-gate/pom.xml .
# Reintentos: Maven Central puede responder 429/rate-limit en CI.
RUN set -eu; \
    for i in 1 2 3 4 5; do \
      if mvn -B -ntp dependency:go-offline; then exit 0; fi; \
      echo "mvn dependency:go-offline failed (attempt $i/5), retrying..."; \
      sleep $((i * 15)); \
    done; \
    echo "mvn dependency:go-offline failed after retries"; \
    exit 1
COPY admin-gate/src src
RUN set -eu; \
    for i in 1 2 3; do \
      if mvn -B -ntp package; then exit 0; fi; \
      echo "mvn package failed (attempt $i/3), retrying..."; \
      sleep $((i * 10)); \
    done; \
    echo "mvn package failed after retries"; \
    exit 1

FROM provectuslabs/kafka-ui:v0.7.2
COPY kafka-ui.yml entra.yml /etc/kafkaui/
COPY --from=admin-gate /build/target/kafka-ui-admin-gate.jar /opt/admin-gate/
# Mismo comando que la imagen base, pero con PropertiesLauncher para sumar /opt/admin-gate al classpath
# (JarLauncher no admite jars externos). La clase principal sale del Start-Class del manifiesto.
CMD ["/bin/sh", "-c", "exec java --add-opens java.rmi/javax.rmi.ssl=ALL-UNNAMED $JAVA_OPTS -Dloader.path=/opt/admin-gate -cp /kafka-ui-api.jar org.springframework.boot.loader.PropertiesLauncher"]
