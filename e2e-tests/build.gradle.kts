import org.springframework.boot.gradle.tasks.bundling.BootJar

plugins {
    java
}

dependencies {
    testImplementation(project(":contracts"))
    testImplementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.awaitility:awaitility")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-rabbitmq")
    testImplementation("tools.jackson.core:jackson-databind")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.postgresql:postgresql")
}

val ordersJar = evaluationDependsOn(":orders-service")
    .tasks.named<BootJar>("bootJar").flatMap { it.archiveFile }
val paymentsJar = evaluationDependsOn(":payments-service")
    .tasks.named<BootJar>("bootJar").flatMap { it.archiveFile }
val topology = rootProject.layout.projectDirectory.file("rabbitmq/definitions.json")
val gateway = rootProject.layout.projectDirectory.dir("gateway")

tasks.test {
    inputs.files(ordersJar, paymentsJar)
    inputs.file(topology)
    inputs.dir(gateway)
    systemProperty("vyshmarket.orders.jar", ordersJar.get().asFile.absolutePath)
    systemProperty("vyshmarket.payments.jar", paymentsJar.get().asFile.absolutePath)
    systemProperty("vyshmarket.rabbitmq.definitions", topology.asFile.absolutePath)
    systemProperty("vyshmarket.gateway.context", gateway.asFile.absolutePath)
}
