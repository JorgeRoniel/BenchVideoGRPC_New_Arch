plugins {
    java
    id("com.google.protobuf") version "0.9.4"
}

group = "com.miguel.tcc"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {

    implementation("io.grpc:grpc-netty:1.66.0")
    implementation("io.grpc:grpc-protobuf:1.66.0")
    implementation("io.grpc:grpc-stub:1.66.0")

    implementation("com.google.protobuf:protobuf-java:3.25.5")

    implementation("org.slf4j:slf4j-simple:2.0.13")

    compileOnly("org.apache.tomcat:annotations-api:6.0.53")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.5"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.66.0"
        }
    }
    generateProtoTasks {
        all().forEach {
            it.plugins {
                create("grpc")
            }
        }
    }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}