// Serveur IMAP/SMTP local, utilisé uniquement pour les essais dans l'émulateur.
plugins { application }
dependencies {
    implementation("com.icegreen:greenmail:2.1.3")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}
application { mainClass = "TestServer" }
java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }
