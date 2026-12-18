plugins {
    `java-library`
}

dependencies {
    api(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    api("org.springframework.amqp:spring-rabbit")
    api("tools.jackson.core:jackson-databind")
}
