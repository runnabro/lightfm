plugins {
    kotlin("jvm") version "2.1.21"
    kotlin("plugin.serialization") version "2.1.21"
}

repositories {
    mavenCentral()
}

val radioMain = layout.projectDirectory.dir("../tool/src/main/kotlin")
val radioTest = layout.projectDirectory.dir("../tool/src/test/kotlin")

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

sourceSets {
    main {
        kotlin {
            srcDir(radioMain)
            exclude("**/DialHaptics.kt")
            exclude("**/HomeScreen.kt")
            exclude("**/HomeViewModel.kt")
            exclude("**/LocationSearchScreen.kt")
            exclude("**/PresetsUi.kt")
            exclude("**/StationRepository.kt")
            exclude("**/TunerUi.kt")
        }
    }
    test {
        kotlin.srcDir(radioTest)
    }
}

dependencies {
    implementation("io.ktor:ktor-client-content-negotiation:3.1.3")
    implementation("io.ktor:ktor-client-core:3.1.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.1.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testImplementation("io.ktor:ktor-client-mock:3.1.3")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
