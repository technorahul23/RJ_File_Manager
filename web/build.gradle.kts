// web: the React + TypeScript + Vite screens. Gradle only runs npm; the output (dist/) is
// copied into the server's resources by the server module.
plugins {
    base
}

val isWindows = System.getProperty("os.name").lowercase().contains("windows")
fun npm(vararg args: String): List<String> =
    if (isWindows) listOf("cmd", "/c", "npm", *args) else listOf("npm", *args)

val npmInstall by tasks.registering(Exec::class) {
    group = "build"
    description = "Installs the exact web packages listed in package-lock.json."
    inputs.files("package.json", "package-lock.json")
    outputs.dir("node_modules")
    commandLine(npm("ci", "--no-audit", "--no-fund"))
}

val npmBuild by tasks.registering(Exec::class) {
    group = "build"
    description = "Type-checks and builds the web app into web/dist."
    dependsOn(npmInstall)
    inputs.dir("src")
    inputs.dir("public")
    inputs.files("index.html", "package.json", "package-lock.json", "tsconfig.json", "vite.config.ts")
    outputs.dir("dist")
    commandLine(npm("run", "build"))
}

val webDist by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}

artifacts {
    add(webDist.name, layout.projectDirectory.dir("dist")) { builtBy(npmBuild) }
}

tasks.named("assemble") { dependsOn(npmBuild) }
tasks.named<Delete>("clean") { delete("dist") }
