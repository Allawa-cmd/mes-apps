import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Logique pure (sans Android) : DNS, filtres de domaines et de mots-cles, decodage de l'IA.
// Testable sur le PC avec `gradle :core:test`.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Version PC d'ONNX Runtime : verifie le vrai modele dans les tests.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
}

tasks.test {
    systemProperty("focus.model", rootProject.file("app/src/main/assets/nudenet_320n.onnx").absolutePath)
    systemProperty("focus.gendermodel", rootProject.file("app/src/main/assets/genderage.onnx").absolutePath)
    // Banc d'essai sur photos : gradle :core:test --tests "*CalibrationTest*" --rerun -Dfocus.calib=<dossier>
    systemProperty("focus.calib", System.getProperty("focus.calib") ?: "")
    // Test contre le vrai DNS Cloudflare Famille : gradle :core:test --tests "*LiveDnsTest*" --rerun -Dfocus.live=true
    systemProperty("focus.live", System.getProperty("focus.live") ?: "")
    systemProperty("focus.debug", System.getProperty("focus.debug") ?: "")
    systemProperty("focus.groups", System.getProperty("focus.groups") ?: "")
    // Rejouer une vraie capture : -Dfocus.screen=<capture.png> -Dfocus.nodes=g,h,d,b;g,h,d,b
    systemProperty("focus.screen", System.getProperty("focus.screen") ?: "")
    systemProperty("focus.nodes", System.getProperty("focus.nodes") ?: "")
    // Sorties du modele homme / femme par groupe : -Dfocus.facestats=<dossier du banc>
    systemProperty("focus.facestats", System.getProperty("focus.facestats") ?: "")
    // Comparer plusieurs reglages de seuils sur le banc : -Dfocus.calib=<dossier> -Dfocus.lab=true (RulesLabTest)
    systemProperty("focus.lab", System.getProperty("focus.lab") ?: "")
    // Detail d'une photo du banc, zone par zone : -Dfocus.calib=<dossier> -Dfocus.explain=groupe/fichier.jpg (RulesLabTest.explain)
    systemProperty("focus.explain", System.getProperty("focus.explain") ?: "")
    // Rejouer les captures du diagnostic du telephone : -Dfocus.replay=<dossier> (ReplayTest)
    systemProperty("focus.replay", System.getProperty("focus.replay") ?: "")
    maxHeapSize = "3g"
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
