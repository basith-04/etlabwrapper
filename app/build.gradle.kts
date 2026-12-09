import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application") version "9.2.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21"
    id("com.google.gms.google-services") version "4.6.0"
}

android {
    namespace = "edu.vjec.campusday"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "edu.vjec.campusday"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin.compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-process:2.10.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jsoup:jsoup:1.21.2")
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-config")
    constraints {
        implementation("androidx.fragment:fragment:1.9.0") {
            because("Firebase transitively requests an old Fragment version incompatible with Activity Result APIs")
        }
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

val firebaseConfig = layout.projectDirectory.file("google-services.json").asFile
val firebaseApplicationId = requireNotNull(android.defaultConfig.applicationId)
val verifyFirebaseConfig by tasks.registering {
    group = "verification"
    description = "Verifies the local Firebase configuration without printing its contents."
    inputs.files(firebaseConfig)
    inputs.property("applicationId", firebaseApplicationId)
    doLast {
        if (!firebaseConfig.isFile) {
            throw GradleException("Missing app/google-services.json. Restore the Campus Day Firebase configuration before building.")
        }
        val config = runCatching { JsonSlurper().parse(firebaseConfig) as? Map<*, *> }.getOrNull()
            ?: throw GradleException("app/google-services.json is not valid Firebase configuration JSON.")
        val project = (config["project_info"] as? Map<*, *>)?.get("project_id")
        val packages = (config["client"] as? List<*>).orEmpty().mapNotNull { client ->
            val info = (client as? Map<*, *>)?.get("client_info") as? Map<*, *>
            (info?.get("android_client_info") as? Map<*, *>)?.get("package_name")
        }
        if (project != "campus-9af14" || firebaseApplicationId !in packages) {
            throw GradleException("app/google-services.json does not match the Campus Day Firebase project and application ID.")
        }
    }
}

tasks.matching { it.name.startsWith("process") && it.name.endsWith("GoogleServices") }.configureEach {
    dependsOn(verifyFirebaseConfig)
}
