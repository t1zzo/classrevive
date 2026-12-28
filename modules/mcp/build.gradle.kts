plugins { `java-library` }
// The Model Context Protocol server: ClassRevive's jobs and results as tools for AI agents. Plain Java, no SDK.
dependencies {
    implementation(project(":workbench"))
    implementation(project(":bytecode"))
}
