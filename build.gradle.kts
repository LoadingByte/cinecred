import com.loadingbyte.cinecred.*
import com.loadingbyte.cinecred.Platform
import org.apache.tools.ant.filters.ReplaceTokens
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.net.URLClassLoader
import java.time.Year
import java.util.*


plugins {
    kotlin("jvm") version "2.3.20"
}

group = "com.loadingbyte"
version = "1.9.2-SNAPSHOT"

val jdkVersion = 25
val slf4jVersion = "2.0.18"
val twelveMonkeysVersion = "3.14.0"
val javacppVersion = "1.5.13"
val ffmpegVersion = "8.0.1-$javacppVersion"
val flatlafVersion = "3.7.2"

// Versions of custom-built native libraries; upon updating, rebuild them following MAINTENANCE.md:
val skiaVersion = "e2ea2eb" // head of branch chrome/m124
val harfBuzzVersion = "14.2.0"
val clipperVersion = "Clipper2_2.0.1"
val zimgVersion = "f6cc75a"
val nfdVersion = "17b6e8c"

val javaProperties = Properties().apply { file("java.properties").reader().use(::load) }
val mainClass = javaProperties.getProperty("mainClass")!!
val addModules = javaProperties.getProperty("addModules").split(' ')
val addOpens = javaProperties.getProperty("addOpens").split(' ')
val splashScreen = javaProperties.getProperty("splashScreen")!!
val javaOptions = javaProperties.getProperty("javaOptions")!!

val locales = Properties().apply { srcMainResources.file("translators.properties").asFile.reader().use(::load) }
    .keys.sortedBy { it as String }.map { Locale.forLanguageTag(it as String) }
val url = "https://cinecred.com"
val vendor = "Felix Mujkanovic"
val email = "felix@cinecred.com"
val copyright = "Copyright \u00A9 ${Year.now().value} $vendor, licensed under the GPLv3 or any later version"
val linuxCategories = listOf("AudioVideo", "Video")


sourceSets {
    register("demo") {
        compileClasspath += sourceSets.main.get().output
        runtimeClasspath += sourceSets.main.get().output
    }
}


java {
    toolchain.languageVersion = JavaLanguageVersion.of(jdkVersion)
}

val natives = Platform.entries.associateWith { platform ->
    configurations.create("${platform.label}Natives") { isTransitive = false }
}

val demoImplementation by configurations.getting { extendsFrom(configurations.implementation.get()) }
val demoRuntimeOnly by configurations.getting { extendsFrom(configurations.runtimeOnly.get()) }

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-collections-immutable:0.4.0")

    // Log to java.util.logging
    implementation(dependencyFactory.create("org.slf4j", "slf4j-jdk14", slf4jVersion))
    // Redirect other logging frameworks to slf4j.
    // JExcelAPI uses log4j. PDFBox uses Jakarta Commons Logging.
    implementation(dependencyFactory.create("org.slf4j", "log4j-over-slf4j", slf4jVersion))
    implementation(dependencyFactory.create("org.slf4j", "jcl-over-slf4j", slf4jVersion))

    // Spreadsheet IO
    implementation("ch.rabanti:nanoxlsx4j:2.5.7")
    implementation("net.sourceforge.jexcelapi:jxl:2.6.12")
    implementation("com.github.miachm.sods:SODS:1.10.1")
    implementation("de.siegmar:fastcsv:4.4.0")

    // Spreadsheet Services
    implementation("com.googlecode.plist:dd-plist:1.29")
    implementation("com.google.oauth-client:google-oauth-client-jetty:1.39.0")
    implementation("com.google.apis:google-api-services-sheets:v4-rev20260610-2.0.0")

    // Raster Image IO
    implementation(dependencyFactory.create("com.twelvemonkeys.imageio", "imageio-psd", twelveMonkeysVersion))
    implementation(dependencyFactory.create("com.twelvemonkeys.imageio", "imageio-tga", twelveMonkeysVersion))
    // JBIG2 and JPEG2000 are commonly found in PDF files.
    implementation("org.apache.pdfbox:jbig2-imageio:3.0.5")
    implementation("com.github.jai-imageio:jai-imageio-jpeg2000:1.4.0")

    // PDF IO
    implementation("org.apache.pdfbox:pdfbox:3.0.6")

    // Video IO
    implementation(dependencyFactory.create("org.bytedeco", "javacpp", javacppVersion))
    implementation(dependencyFactory.create("org.bytedeco", "ffmpeg", ffmpegVersion))
    for (platform in Platform.entries) {
        val nat = natives.getValue(platform)
        nat(dependencyFactory.create("org.bytedeco", "javacpp", javacppVersion, platform.slugJavacpp, null))
        nat(dependencyFactory.create("org.bytedeco", "ffmpeg", ffmpegVersion, "${platform.slugJavacpp}-gpl", null))
    }

    // UI
    implementation("com.miglayout:miglayout-swing:11.4.3")
    implementation(dependencyFactory.create("com.formdev", "flatlaf", flatlafVersion, "no-natives", null))
    for (p in Platform.entries) {
        val nat = natives.getValue(p)
        nat(dependencyFactory.create("com.formdev", "flatlaf", flatlafVersion, p.slugFlatLaf, p.os.codeLibExt))
    }
    implementation("com.github.weisj:jsvg:2.1.0")
    implementation("org.commonmark:commonmark:0.29.0")

    // Testing
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

configurations.configureEach {
    // JExcelAPI/PDFBox: We replace their log4j and commons-logging dependencies with slf4j bridges.
    exclude("log4j", "log4j")
    exclude("commons-logging", "commons-logging")

    // Google Client: This dependency is totally empty and only serves to avoid some conflict not relevant to us.
    exclude("com.google.guava", "listenablefuture")

    // JAI ImageIO JPEG2000: Core reimplements already supported formats. We copied the few actually required sources.
    exclude("com.github.jai-imageio", "jai-imageio-core")
}


tasks.withType<JavaCompile>().configureEach {
    options.release = jdkVersion
    options.compilerArgs = listOf("--add-modules", addModules.joinToString(","))
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions.jvmTarget = JvmTarget.fromTarget(jdkVersion.toString())
}


val writeVersionFile by tasks.registering(WriteFile::class) {
    text = version.toString()
    outputFile = layout.buildDirectory.file("generated/version/version")
}

val writeCopyrightFile by tasks.registering(WriteFile::class) {
    text = copyright
    outputFile = layout.buildDirectory.file("generated/copyright/copyright")
}

val drawSplash by tasks.registering(DrawSplash::class) {
    version = project.version.toString()
    logoFile = srcMainResources.file("branding/logo.svg")
    reguFontFile = srcMainResources.file("fonts/Titillium-RegularUpright.otf")
    semiFontFile = srcMainResources.file("fonts/Titillium-SemiboldUpright.otf")
    outputFile = layout.buildDirectory.file("generated/splash/splash.png")
}

val collectPOMLicenses by tasks.registering(CollectPOMLicenses::class) {
    moduleComponentIds = configurations.runtimeClasspath
        .flatMap { it.incoming.artifacts.resolvedArtifacts }
        .map { it.mapNotNull { artifact -> artifact.id.componentIdentifier as? ModuleComponentIdentifier } }
    outputDir = layout.buildDirectory.dir("generated/licenses")
}

tasks.processResources {
    from(writeVersionFile)
    from(writeCopyrightFile)
    from(drawSplash)
    from("CHANGELOG.md")
    into("licenses") {
        from("LICENSE")
        rename("LICENSE", "Cinecred-LICENSE")
    }
    // Collect all licenses (and related files) from the dependencies.
    // Rename these files such that each one carries the name of the JAR it originated from.
    for (artifact in configurations.runtimeClasspath.get().incoming.artifacts.resolvedArtifacts.get()) {
        val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: continue
        from(zipTree(artifact.file)) {
            include(listOf("COPYRIGHT", "LICENSE", "NOTICE", "README").map { "**/*$it*" })
            eachFile { path = "licenses/libraries/${id.module}-${file.nameWithoutExtension}" }
            includeEmptyDirs = false
        }
    }
    into("licenses/libraries") {
        from(collectPOMLicenses)
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
}


val platformNativesTasks = Platform.entries.associateWith { platform ->
    tasks.register<Sync>("${platform.label}Natives") {
        // Collect all natives for the platform in a single directory.
        from(srcMainNatives(platform)) {
            include("*.${platform.os.codeLibExt}")
        }
        for (file in natives.getValue(platform))
            if (file.extension == platform.os.codeLibExt)
                from(file) {
                    eachFile { if ("flatlaf" in name) name = platform.os.codeLib("flatlaf-${platform.slugFlatLaf}") }
                }
            else
                from(zipTree(file)) {
                    include("**/*.${platform.os.codeLibExt}*")
                    exclude("**/*avdevice*", "**/*avfilter*", "**/*postproc*")
                }
        into(layout.buildDirectory.dir("natives/${platform.slug}"))
        eachFile { path = name }
        includeEmptyDirs = false
    }
}


run {
    val os = System.getProperty("os.name").lowercase()
    val platform = when {
        os.startsWith("windows") -> Platform.WINDOWS
        os.startsWith("mac") -> if (System.getProperty("os.arch") == "aarch64") Platform.MAC_ARM else Platform.MAC_X86
        os.startsWith("linux") -> Platform.LINUX
        else -> return@run
    }
    val platformNatives = platformNativesTasks.getValue(platform)
    val mainClass_ = mainClass
    val jvmArgs_ = listOf(
        "-Djava.library.path=${platformNatives.get().destinationDir}",
        "--add-modules", addModules.joinToString(",")
    ) + addOpens.flatMap { listOf("--add-opens", "$it=ALL-UNNAMED") } + javaOptions.split(" ")

    tasks.register<JavaExec>("run") {
        group = "Execution"
        description = "Runs the program."
        dependsOn(platformNatives)
        classpath(sourceSets.main.map { it.runtimeClasspath })
        mainClass = mainClass_
        jvmArgs = jvmArgs_ + "-splash:${tasks.processResources.get().destinationDir}/$splashScreen"
    }

    tasks.register<JavaExec>("runDemo") {
        group = "Execution"
        description = "Runs the demo."
        dependsOn(platformNatives)
        classpath(sourceSets.named("demo").map { it.runtimeClasspath })
        mainClass = "com.loadingbyte.cinecred.DemoMain"
        jvmArgs = jvmArgs_ + listOf("--add-opens", "java.desktop/javax.swing=ALL-UNNAMED")
    }

    tasks.test {
        useJUnitPlatform()
        dependsOn(platformNatives)
        jvmArgs = jvmArgs_
    }
}


val drawOSImagesTasks = Platform.OS.entries.associateWith { os ->
    // Draw the images that are needed for the OS.
    tasks.register<DrawImages>("draw${os.slug.capitalized()}Images") {
        version = project.version.toString()
        forOS = os
        emblemFile = srcMainResources.file("branding/emblem.svg")
        semiFontFile = srcMainResources.file("fonts/Titillium-SemiboldUpright.otf")
        boldFontFile = srcMainResources.file("fonts/Titillium-BoldUpright.otf")
        outputDir = layout.buildDirectory.dir("generated/packaging/${os.slug}")
    }
}

val writeAppStreamFile by tasks.registering(WriteAppStreamFile::class) {
    version = project.version.toString()
    summaries = mainBundles.mapValues { it.getString("slogan") }
    descriptions = mainBundles.mapValues { it.getString("teaser") }
    homepage = url
    developer = vendor
    updateContact = email
    categories = linuxCategories
    outputFile = layout.buildDirectory.file("generated/appStreamFile/cinecred.metainfo.xml")
}

val preparePlatformPackagingTasks = Platform.entries.map { platform ->
    // Collect all files needed for packaging in a folder.
    tasks.register<Sync>("prepare${platform.label.capitalized()}Packaging") {
        doFirst {
            if (!Regex("\\d+\\.\\d+\\.\\d+").matches(version.toString()))
                throw GradleException("Non-release versions cannot be packaged.")
        }
        group = "Packaging Preparation"
        description = "Prepares files for building a ${platform.label.capitalized()} package on that platform."
        into(layout.buildDirectory.dir("packaging/${platform.slug}"))
        // Copy the packaging scripts and fill in some variables. Note that we
        // don't select the scripts by platform here because that's not worth the effort.
        from("packaging") {
            val mainJarName = tasks.jar.get().archiveFileName.get()
            val tokens = mapOf(
                "VERSION" to version,
                "MAIN_JAR" to mainJarName,
                "MAIN_CLASS" to mainClass,
                "JAVA_OPTIONS" to "-Djava.library.path=\$APPDIR" +
                        " --add-modules ${addModules.joinToString(",")} " +
                        addOpens.joinToString(" ") { "--add-opens $it=ALL-UNNAMED" } +
                        " -splash:\$APPDIR/$splashScreen $javaOptions",
                "OS" to platform.os.slug,
                "ARCH" to platform.arch.slug,
                "ARCH_TEMURIN" to platform.arch.slugTemurin,
                "ARCH_WIX" to platform.arch.slugWix,
                *mainBundles.get().map { (l, b) -> "SLOGAN_$l".uppercase() to b.getString("slogan") }.toTypedArray(),
                "TEASER_EN" to mainBundles.get().getValue(Locale.ENGLISH).getString("teaser").wrap(80),
                "URL" to url,
                "VENDOR" to vendor,
                "EMAIL" to email,
                "COPYRIGHT" to copyright,
                "MAC_BUNDLE_LOCALIZATIONS" to locales.joinToString("\n") { locale ->
                    "    <string>${locale.toLanguageTag()}</string>"
                },
                "LINUX_SHORTCUT_COMMENTS" to mainBundles.get().entries.joinToString("\n") { (locale, bundle) ->
                    "Comment" + (if (locale == Locale.ENGLISH) "" else "[$locale]") + "=" + bundle.getString("slogan")
                },
                "LINUX_SHORTCUT_CATEGORIES" to linuxCategories.joinToString(";", postfix = ";"),
                "DEB_CONTROL_TEASER" to mainBundles.get().getValue(Locale.ENGLISH).getString("teaser")
                    .wrap(79).replace("\n\n", "\n.\n").prependIndent(" "),
                "LEGAL_PATH_RUNTIME" to when (platform.os) {
                    Platform.OS.WINDOWS -> "runtime\\legal"
                    Platform.OS.MAC -> "runtime/Contents/Home/legal"
                    Platform.OS.LINUX -> "lib/runtime/legal"
                },
                "LEGAL_PATH_APP" to when (platform.os) {
                    Platform.OS.WINDOWS -> "app\\$mainJarName"
                    Platform.OS.MAC -> "app/$mainJarName"
                    Platform.OS.LINUX -> "lib/app/$mainJarName"
                }
            )
            filter<ReplaceTokens>("tokens" to tokens)
        }
        into("app") {
            from(tasks.jar)
            from(configurations.runtimeClasspath)
            from(platformNativesTasks[platform])
            from(drawSplash)
        }
        into("images") {
            from(drawOSImagesTasks[platform.os])
        }
        into("resources/linux") {
            from(writeAppStreamFile)
        }
    }
}

tasks.register("preparePackaging") {
    group = "Packaging Preparation"
    description = "For each platform, prepares files for building a package for that platform on that platform."
    dependsOn(preparePlatformPackagingTasks)
}


val mergeServices by tasks.registering(MergeServices::class) {
    classpath.from(configurations.runtimeClasspath)
    outputDir = layout.buildDirectory.dir("generated/allJar/services")
}

tasks.register<Jar>("allJar") {
    group = "Build"
    description = "Assembles a jar archive containing the program classes and all dependencies, excluding natives."
    archiveClassifier = "all"
    manifest.attributes(
        "Main-Class" to mainClass,
        "SplashScreen-Image" to splashScreen,
        "Enable-Native-Access" to "ALL-UNNAMED",
        "Add-Opens" to addOpens.joinToString(" ")
    )
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.map { it.output })
    from(configurations.runtimeClasspath.map { it.map(::zipTree) }) {
        exclude("META-INF/**", "**/module-info.class")
    }
    into("META-INF/services") {
        from(mergeServices)
    }
}


val checkoutSkia by tasks.registering(CheckoutGitRef::class) {
    uri = "https://skia.googlesource.com/skia.git"
    ref = skiaVersion
    patch = "/skia.patch"
    repositoryDir = layout.buildDirectory.dir("repositories/skia")
}

val checkoutHarfBuzz by tasks.registering(CheckoutGitRef::class) {
    uri = "https://github.com/harfbuzz/harfbuzz.git"
    ref = harfBuzzVersion
    repositoryDir = layout.buildDirectory.dir("repositories/harfbuzz")
}

val checkoutClipper by tasks.registering(CheckoutGitRef::class) {
    uri = "https://github.com/AngusJohnson/Clipper2.git"
    ref = clipperVersion
    repositoryDir = layout.buildDirectory.dir("repositories/clipper")
}

val checkoutZimg by tasks.registering(CheckoutGitRef::class) {
    uri = "https://github.com/sekrit-twc/zimg.git"
    ref = zimgVersion
    submodules = true
    patch = "/zimg.patch"
    repositoryDir = layout.buildDirectory.dir("repositories/zimg")
}

val checkoutNFD by tasks.registering(CheckoutGitRef::class) {
    uri = "https://github.com/btzy/nativefiledialog-extended.git"
    ref = nfdVersion
    repositoryDir = layout.buildDirectory.dir("repositories/nfd")
}

for (platform in Platform.entries) {
    tasks.register<BuildCLib>("buildCLibFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the CLib native library for ${platform.label.capitalized()}."
        forPlatform = platform
        clibDir = srcClibC
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("clib"))
    }

    tasks.register<BuildSkia>("buildSkiaFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the Skia native library for ${platform.label.capitalized()}."
        forPlatform = platform
        repositoryDir = checkoutSkia.flatMap { it.repositoryDir }
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("skia"))
    }

    tasks.register<BuildSkiaCAPI>("buildSkiaCAPIFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the Skia CAPI native library for ${platform.label.capitalized()}."
        forPlatform = platform
        capiDir = srcSkiacapiCpp
        repositoryDir = checkoutSkia.flatMap { it.repositoryDir }
        linkedFile = srcMainNatives(platform).file(platform.os.importLib("skia"))
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("skiacapi"))
    }

    tasks.register<BuildHarfBuzz>("buildHarfBuzzFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the HarfBuzz native library for ${platform.label.capitalized()}."
        forPlatform = platform
        repositoryDir = checkoutHarfBuzz.flatMap { it.repositoryDir }
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("harfbuzz"))
    }

    tasks.register<BuildClipper>("buildClipperFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the Clipper native library for ${platform.label.capitalized()}."
        forPlatform = platform
        capiDir = srcClippercapiCpp
        repositoryDir = checkoutClipper.flatMap { it.repositoryDir }
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("clipper"))
    }

    tasks.register<BuildZimg>("buildZimgFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the zimg native library for ${platform.label.capitalized()}."
        forPlatform = platform
        repositoryDir = checkoutZimg.flatMap { it.repositoryDir }
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("zimg"))
    }

    if (platform == Platform.LINUX)
        tasks.register<BuildNFD>("buildNFDFor${platform.label.capitalized()}") {
            group = "Native"
            description = "Builds the NFD native library for ${platform.label.capitalized()}."
            repositoryDir = checkoutNFD.flatMap { it.repositoryDir }
            outputFile = srcMainNatives(platform).file(platform.os.codeLib("nfd"))
        }

    tasks.register<BuildDeckLinkCAPI>("buildDeckLinkCAPIFor${platform.label.capitalized()}") {
        group = "Native"
        description = "Builds the DeckLink CAPI native library for ${platform.label.capitalized()}."
        forPlatform = platform
        capiDir = srcDecklinkcapiCpp
        outputFile = srcMainNatives(platform).file(platform.os.codeLib("decklinkcapi"))
    }
}

tasks.register<Jextract>("jextractCLib") {
    group = "Native"
    description = "Extracts Java bindings for the CLib native library."
    targetPackage = "com.loadingbyte.cinecred.natives.clib"
    headerFile = srcClibC.file("clib.h")
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractSkiaCAPI") {
    group = "Native"
    description = "Extracts Java bindings for the Skia CAPI native library."
    targetPackage = "com.loadingbyte.cinecred.natives.skiacapi"
    headerFile = srcSkiacapiCpp.file("skiacapi.h")
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractSkcms") {
    group = "Native"
    description = "Extracts Java bindings for skcms, which is part of the Skia native library."
    targetPackage = "com.loadingbyte.cinecred.natives.skcms"
    addSkcmsIncludes()
    headerFile = checkoutSkia.flatMap { it.repositoryDir.file("modules/skcms/skcms.h") }
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractHarfBuzz") {
    group = "Native"
    description = "Extracts Java bindings for the HarfBuzz native library."
    targetPackage = "com.loadingbyte.cinecred.natives.harfbuzz"
    headerClassName = "hb_h"
    addHarfBuzzIncludes()
    includeDir = checkoutHarfBuzz.flatMap { it.repositoryDir.dir("src") }
    headerFile = includeDir.map { it.file("hb-subset.h") }
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractClipperCAPI") {
    group = "Native"
    description = "Extracts Java bindings for the Clipper CAPI native library."
    targetPackage = "com.loadingbyte.cinecred.natives.clippercapi"
    headerFile = srcClippercapiCpp.file("clippercapi.h")
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractZimg") {
    group = "Native"
    description = "Extracts Java bindings for the zimg native library."
    targetPackage = "com.loadingbyte.cinecred.natives.zimg"
    addZimgIncludes()
    headerFile = checkoutZimg.flatMap { it.repositoryDir.file("src/zimg/api/zimg.h") }
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractNFD") {
    group = "Native"
    description = "Extracts Java bindings for the NFD native library."
    targetPackage = "com.loadingbyte.cinecred.natives.nfd"
    addNFDIncludes()
    headerFile = checkoutNFD.flatMap { it.repositoryDir.file("src/include/nfd.h") }
    outputDir = srcMainJava
}

tasks.register<Jextract>("jextractDeckLinkCAPI") {
    group = "Native"
    description = "Extracts Java bindings for the DeckLink CAPI native library."
    targetPackage = "com.loadingbyte.cinecred.natives.decklinkcapi"
    headerFile = srcDecklinkcapiCpp.file("decklinkcapi.h")
    outputDir = srcMainJava
}


val srcMainJava get() = layout.projectDirectory.dir("src/main/java")
val srcMainResources get() = layout.projectDirectory.dir("src/main/resources")

val srcMainNatives get() = layout.projectDirectory.dir("src/main/natives")
fun srcMainNatives(platform: Platform) = srcMainNatives.dir(platform.slug)

val srcClibC get() = layout.projectDirectory.dir("src/clib/c")
val srcSkiacapiCpp get() = layout.projectDirectory.dir("src/skiacapi/cpp")
val srcClippercapiCpp get() = layout.projectDirectory.dir("src/clippercapi/cpp")
val srcDecklinkcapiCpp get() = layout.projectDirectory.dir("src/decklinkcapi/cpp")

val mainBundles: Provider<Map<Locale, ResourceBundle>> = provider {
    val loader = URLClassLoader(arrayOf(srcMainResources.dir("l10n").asFile.toURI().toURL()))
    val control = ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES)
    locales
        // Put English in front because in the files we create, it usually appears without a language marker.
        .sortedBy { locale -> if (locale == Locale.ENGLISH) "" else "$locale" }
        .associateWith { locale -> ResourceBundle.getBundle("strings", locale, loader, control) }
}


fun <K, V, R> Provider<Map<K, V>>.mapValues(t: (V) -> R): Provider<Map<K, R>> = map { it.mapValues { (_, v) -> t(v) } }
fun String.capitalized(): String = replaceFirstChar(Char::uppercase)

fun String.wrap(lineLen: Int): String = split("\n").joinToString("\n") { line ->
    StringBuilder(line).also { sb ->
        var i = 0
        while (i + lineLen < sb.length && sb.lastIndexOf(" ", i + lineLen).also { i = it } != -1) sb.setCharAt(i, '\n')
    }
}
