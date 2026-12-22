pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // PDF 引擎 MuPDF 的官方仓库，只从这里取它这一个包
        exclusiveContent { forRepository { maven("https://maven.ghostscript.com") }; filter { includeGroup("com.artifex.mupdf") } }
    }
}
rootProject.name = "zhanjuan"
include(":core", ":app")
