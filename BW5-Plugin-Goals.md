# BW5 Maven Plugin — Goals Reference

User-facing reference for all plugin goals. Describes what each goal does, the parameters it accepts, and how to invoke it.

---

## Table of Contents

| Goal | Summary | Default phase |
|---|---|---|
| [`init`](#init) | Generates a `pom.xml` for an existing BW5 project | _(standalone)_ |
| [`bwear`](#bwear) | Packages the project as a deployable EAR | `package` |
| [`bw5module`](#bw5module) | Packages a library as a projlib | `package` |
| [`validate`](#validate) | Validates project structure and integrity | `verify` |
| [`check-image`](#check-image) | Checks that a container image provides what the EAR needs | `verify` |
| [`deploy-config`](#deploy-config) | Generates environment-specific deployment configuration files | `generate-resources` |
| [`site`](#site) | Generates an HTML documentation site | `site` |
| [`run`](#run) | Runs the BW5 application locally | _(standalone)_ |
| [`designer-setup`](#designer-setup) | Syncs Maven dependencies for TIBCO Designer | _(standalone)_ |
| [Build lifecycle goals](#build-lifecycle-goals) | Internal goals invoked automatically by Maven | various |

---

## `init`

Generates an initial `pom.xml` for an existing BW5 project. It inspects the project folder for TIBCO Designer descriptor files (`.archive` or `.libbuilder`) to automatically determine the packaging type and seed the Maven coordinates.

> **When to use:** The first time you bring a BW5 project under Maven. Run it once per project.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `projectDir` | `bw5.init.projectDir` | `${basedir}` | Root directory of the BW5 project |
| `groupId` | `groupId` | `com.tibco` | Maven groupId for the generated project |
| `artifactId` | `artifactId` | _(from descriptor)_ | Maven artifactId. If omitted, derived from the `.archive` or `.libbuilder` name |
| `version` | `version` | `1.0.0-SNAPSHOT` | Maven version for the generated project |
| `force` | `bw5.init.force` | `false` | If `true`, overwrites an existing `pom.xml`. See warning below. |
| `packaging` | `bw5.init.packaging` | _(auto-detected)_ | `bwear` or `projlib`. Overrides the detection from the descriptor files (`.archive` → `bwear`, `.libbuilder` → `projlib`) |
| `archiveFile` | `bw5.init.archiveFile` | _(auto-detected)_ | Explicit `.archive` descriptor, e.g. one in a subdirectory. Forces `bwear` |
| `libBuilderFile` | `bw5.init.libBuilderFile` | _(auto-detected)_ | Explicit `.libbuilder` descriptor outside `<projectDir>/` or `<projectDir>/Library/`. Forces `projlib` |

### Examples

```bash
# Generate pom.xml in the current directory (EAR project)
mvn com.tibco.bw:bw5-maven-plugin:init \
  -DgroupId=com.mycompany.bw \
  -DartifactId=my-main-process \
  -Dversion=2.1.0-SNAPSHOT

# Generate pom.xml for a project in another folder
mvn com.tibco.bw:bw5-maven-plugin:init \
  -Dbw5.init.projectDir=/path/to/bw5-project \
  -DgroupId=com.mycompany.bw

# Regenerate an existing pom.xml — re-supply ALL coordinates explicitly
mvn com.tibco.bw:bw5-maven-plugin:init \
  -Dbw5.init.force=true \
  -DgroupId=com.mycompany.bw \
  -DartifactId=my-main-process \
  -Dversion=2.1.0-SNAPSHOT
```

> **Warning — `force=true` rewrites from scratch.** This goal is a one-shot scaffolding tool. When `force=true` is used the existing `pom.xml` is **not read** — its current values are discarded. Any coordinate not explicitly supplied via `-D` is re-derived from the descriptor file name (`artifactId`) or reset to its default (`version` → `1.0.0-SNAPSHOT`). Always re-supply every value you previously overrode, or edit the `pom.xml` directly instead.

The plugin auto-detects the project type:
- `.archive` found → generates `pom.xml` with `packaging = bwear`
- `.libbuilder` found → generates `pom.xml` with `packaging = projlib`
- `.designtimelibs` found → includes the discovered dependencies as commented stubs in the `pom.xml` for review

---

## `bwear`

Packages the BW5 project as an EAR (Enterprise Archive) file ready to deploy to a TIBCO BusinessWorks domain. **No TIBCO installation required.**

The EAR contains:
- **PAR** (Process Archive): `.process` files and the `TIBCO.xml` descriptor
- **SAR** (Shared Archive): shared resources such as schemas, connections, etc.
- Optional deployment configuration files (XML, properties, YAML)

> **When to use:** To compile and package the project for delivery or deployment. Normally invoked via `mvn package`.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `bwProjectPath` | `bw5.bwProjectPath` | `${basedir}` | Root directory of the BW5 sources |
| `archiveName` | `bw5.archiveName` | `${project.artifactId}` | Application name used in `TIBCO.xml`, `manifest-bw5.json`, and as PAR name. Overridden by the descriptor's own name when a `.archive` file is present |
| `archiveDescriptorFile` | `bw5.archiveDescriptorFile` | _(auto-detected)_ | Path to the Designer `.archive` file. When not set, the plugin scans the project **recursively** for a `*.archive` file (typically under `Deployment/`), skipping `target/`, `.git`, `.svn` |
| `includeSharedArchive` | `bw5.includeSharedArchive` | `true` | If `false`, the SAR is not included in the EAR |
| `sharedArchiveName` | `bw5.sharedArchiveName` | `Shared Archive` | Name of the SAR inside the EAR |
| `generateDeployXml` | `bw5.generateDeployXml` | `true` | Generates the AppManage-native deployment XML (global variables + `<repoInstances>` + `<services>`) |
| `generateProperties` | `bw5.generateProperties` | `true` | Generates a flat `.properties` deployment file (global variables) |
| `generateServicesProperties` | `bw5.generateServicesProperties` | `true` | Generates the flat `-services.properties` file (bindings/processes, `bw[<par>]/...` keys) |
| `generateValuesYaml` | `bw5.generateValuesYaml` | `true` | Generates a `-values.yaml` file for Helm (BW5 Platform) |
| `generateStandaloneValuesYaml` | `bw5.generateStandaloneValuesYaml` | `true` | Generates a `-values-standalone.yaml` file for the `bw5-app` Helm chart of BW5 Containers: `image`, `appConfig` (with `adapterApp` from whether the EAR ships an adapter archive) and the global variables as flat `appProps` / `appSecrets` |
| `imageRepository` | `bw5.image.repository` | _(placeholder)_ | `image.repository` of `-values-standalone.yaml`. When not set, `registry.example.com/apps/<artifactId>` is written, flagged `CHANGE ME` |
| `imageTag` | `bw5.image.tag` | _(project version)_ | `image.tag` of `-values-standalone.yaml` |
| `workload` | `bw5.workload` | _(chart default)_ | `deployment` or `statefulset` in `-values-standalone.yaml`. `statefulset` adds the chart's `statefulset` block (defaults, empty `volumeClaimTemplates` flagged `CHANGE ME`). Processes keeping state on the pod's disk (Checkpoint activities, File Poller starters) are listed in the file and warned about either way, as hints |
| `globalPropertiesFile` | `bw5.deployConfig.globalPropertiesFile` | — | `.properties` file with global variable overrides applied to all modules in the build |
| `projectPropertiesFile` | `bw5.deployConfig.projectPropertiesFile` | — | `.properties` file with overrides specific to this project |
| `globalServicePropertiesFile` | `bw5.deployConfig.globalServicePropertiesFile` | — | `.properties` file with common/shared service (bindings/processes) overrides, merged at a lower priority than `servicePropertiesFile` |
| `servicePropertiesFile` | `bw5.deployConfig.servicePropertiesFile` | — | `.properties` file with per-project service (bindings/processes) overrides merged into `-services.properties`. Wins over `globalServicePropertiesFile` unless `projectPropertiesPrecedence=false`; also honours `bw5.service.*` |
| `projectPropertiesPrecedence` | `bw5.deployConfig.projectPropertiesPrecedence` | `true` | Which level wins when a common and a project file set the same key (global variables **and** service properties). `true` = project wins; `false` = global/common wins |
| `deployDescription` | `bw5.deploy.description` | _(empty)_ | Application `<description>` in the generated `-deploy.xml`; legacy `-Ddeploy.description` is also honoured |
| `deployContact` | `bw5.deploy.contact` | _(empty)_ | Application `<contact>` in the generated `-deploy.xml`; legacy `-Ddeploy.contact` is also honoured |
| — | `project.package.directory` | `${project.build.directory}` | Directory the EAR and the deployment files are written to, when defined (fastconnect property). Intermediate files stay in `target/` |
| — | `deploy.descriptor.final` | `<package dir>/<finalName>-deploy.xml` | Path and name of the `-deploy.xml`, when defined (fastconnect property, e.g. `${project.package.directory}/${project.build.finalName}-qa-final.xml`; an unresolved `${project.package.directory}` is taken as the output directory) |
| `skipResolveDependencies` | `bw5.bwear.skipResolveDependencies` | `false` | If `true`, skips copying dependencies to the build directory |
| `earOnly` | `bw5.earOnly` | `false` | If `true`, only assembles the EAR without generating any deployment configuration files |
| `oldJavaCustomFunctions` | `bw5.oldJavaCustomFunctions` | `false` | If `true`, uses the `.javaxpath` bytecode already embedded in the source files instead of freshly compiled classes |
| `skipManifest` | `bw5.skipManifest` | `false` | If `true`, skips generating `manifest-bw5.json` |
| `includeFolderMetadata` | `bw5.includeFolderMetadata` | `false` | **Deprecated, ignored.** `.folder` files are packaged as `buildear` does: only those holding adapter metadata |
| `copybookEncoding` | `bw5.copybookEncoding` | `ISO-8859-1` | Charset used to read raw `.cpy` COBOL copybooks. The default preserves every byte; `buildear` reads them as UTF-8 and corrupts non-ASCII text — set `UTF-8` to reproduce it exactly |
| `extraEngineProperties` | `bw5.extraEngineProperties` | — | Extra `name=value` engine properties appended to each PAR's Adapter SDK Properties, with their `java.property.` twin (e.g. `com.tibco.plugin.restjson.escape.unicodeInText=true`). For toggles an administrator would add to `bwengine.xml` |
| `archiveDescriptorFilterProcesses` | `bw5.archiveDescriptorFilterProcesses` | `false` | **Deprecated, ignored.** Reachability filtering is applied automatically when the `.archive` lists processes |
| `skip` | `bw5.skip` | `false` | If `true`, skips the goal entirely |

### Examples

```bash
# Standard build: produces the EAR and all deployment configuration files
mvn package

# Build with environment-specific global variable overrides for staging
mvn package \
  -Dbw5.deployConfig.globalPropertiesFile=config/global-staging.properties \
  -Dbw5.deployConfig.projectPropertiesFile=config/my-process-staging.properties

# EAR only, no deployment configuration files
mvn package -Dbw5.earOnly=true

# Skip the plugin entirely (e.g. when only installing dependencies)
mvn install -Dbw5.skip=true
```

**Sample `global-staging.properties`:**
```properties
# Format: global_variable_name = value
DB_HOST=db-staging.mycompany.com
DB_PORT=1521
MAX_RETRIES=3
```

---

## `bw5module`

Packages a BW5 library project as a `.projlib` (Project Library) file. A projlib is a ZIP archive containing processes, schemas, and shared resources that other BW5 projects can consume as a Maven dependency.

> **When to use:** When building a reusable BW5 shared library. Normally invoked via `mvn package` in projects with `packaging = projlib`.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `bwProjectPath` | `bw5.bwProjectPath` | `${basedir}` | Root directory of the BW5 sources |
| `libBuilderFile` | `bw5.libBuilderFile` | _(auto-detected)_ | Path to the `.libbuilder` descriptor. When present, its resources plus the project resources they reference (transitively) and any `.javaxpath` functions are packaged, as `buildlibrary` does |
| `skip` | `bw5.skip` | `false` | If `true`, skips the goal entirely |

### Examples

```bash
# Standard library build
mvn package

# Explicitly specify the libbuilder descriptor
mvn package -Dbw5.libBuilderFile=Library/my-library.libbuilder
```

Install the projlib to the local Maven repository with `mvn install`, then declare it as a dependency from any EAR project:

```xml
<!-- In the EAR project's pom.xml -->
<dependency>
  <groupId>com.mycompany.bw</groupId>
  <artifactId>my-common-library</artifactId>
  <version>1.5.0</version>
  <type>projlib</type>
</dependency>
```

---

## `validate`

Validates the structure and integrity of a BW5 project without requiring TIBCO to be installed. Catches problems before packaging or deployment.

**What it checks:**
- XML well-formedness of all `.process`, `.substvar`, `.archive`, and `.aliaslib` files
- That every process declared in the `.archive` descriptor actually exists on disk
- Valid process names and absence of duplicates
- Global variables: referenced but not defined, and (optionally) defined but never referenced
- Maven dependencies resolved — projlibs and JARs present in the repository
- XPath expression syntax in activity mappings and transition conditions

> **When to use:** As a quality gate in CI/CD pipelines before packaging, or locally before committing changes.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `failOnError` | `bw5.validate.failOnError` | `false` | If `true`, fails the build when errors are found |
| `failOnWarning` | `bw5.validate.failOnWarning` | `false` | If `true`, fails the build when warnings are present |
| `showUnusedGVars` | `bw5.validate.showUnusedGVars` | `false` | Reports global variables that are defined in `.substvar` files but never referenced |
| `skipXPath` | `bw5.validate.skipXPath` | `false` | Skips XPath expression syntax checking |
| `skipResolveDependencies` | `bw5.validate.skipResolveDependencies` | `false` | Skips resolving dependencies before validation |
| `skip` | `bw5.skip` | `false` | If `true`, skips the goal entirely |

### Examples

```bash
# Informational validation — reports issues without failing the build
mvn verify

# Strict validation for CI: fail on any error or warning
mvn verify \
  -Dbw5.validate.failOnError=true \
  -Dbw5.validate.failOnWarning=true \
  -Dbw5.validate.showUnusedGVars=true

# Quick validation without XPath checking (faster)
mvn verify -Dbw5.validate.skipXPath=true
```

---

## `check-image`

Checks, without running anything, that a container image provides everything the application EAR needs at runtime, so an incomplete image is caught in the build instead of when the container starts. The EAR and the image are inspected statically (archive entries, class names, palette descriptors).

**What it checks:**
- Activity classes and palette types used by the processes and shared resources are provided by a plugin on the engine classpath
- Activities saved by Designer without their palette (`*MISSING: ...`)
- Adapters needed by each AAR are installed, and (BW5 container base image) that the start-up script would start them
- Classes used by custom Java code (Java Code, Java Method, Java To XML, Java Global Instance, custom functions), JDBC drivers and JNDI context factories: in the EAR, the image Java runtime or the engine classpath
- Alias library jars
- Plugins installed but not used by the EAR (reported, not an error)

**Base image** (set exactly one): a local Docker image (`bw5.imageCheck.image`, pulled from its registry when Docker does not have it) or a tarball made with `docker save` (`bw5.imageCheck.imageArchive`).

**Contributions.** The base image receives plugins and adapters at start-up. To check an image together with the contributions it will get, give them as plain zips available on disk, no `contribution.json` needed (`bw5.imageCheck.contribsDir` for every `*.zip` of a folder, or the `contribZips` list), or give the whole artifacts folder (`bw5.imageCheck.artifactsDir`, with `contribs/<name>/contribution.json` and `supplements/`). A zip holding `<name>/<version>/bin/...` is installed as an adapter, any other zip as a plugin, as the start-up script does. Only one adapter is started per image, so give the zips of one adapter per run. Supplements are only read from `artifactsDir`.

> **When to use:** In CI after `bwear`, to stop a pipeline before publishing an application whose base image lacks a plugin, adapter or library.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `image` | `bw5.imageCheck.image` | | Image reference, local or remote |
| `imageArchive` | `bw5.imageCheck.imageArchive` | | `docker save` tarball (Docker or OCI layout) |
| `ear` | `bw5.imageCheck.ear` | `<finalName>.ear` in the package directory | EAR to check |
| `contribsDir` | `bw5.imageCheck.contribsDir` | | Folder with plugin / adapter zips |
| `contribZips` | _(none; list in the pom)_ | | Individual zips, added to those of `contribsDir` |
| `artifactsDir` | `bw5.imageCheck.artifactsDir` | | Folder mounted on `/app/artifacts` |
| `imageTibcoHome` | `bw5.imageCheck.tibcoHome` | `TIBCO_HOME` of the image, else `/opt/tibco` | TIBCO home inside the image |
| `tempDir` | `bw5.imageCheck.tempDir` | `java.io.tmpdir` | Where the image is unpacked temporarily |
| `jsonReport` | `bw5.imageCheck.jsonReport` | | Also write the report as JSON |
| `verbose` | `bw5.imageCheck.verbose` | `false` | List every type, Java runtime class and classpath entry |
| `failOnError` | `bw5.imageCheck.failOnError` | `true` | Fail the build when something is missing; when `false` it is logged as a warning |
| `failOnWarning` | `bw5.imageCheck.failOnWarning` | `false` | Fail the build on warnings too |
| `skipImageCheck` | `bw5.imageCheck.skip` | `false` | Skip this goal (`bw5.skip` also skips it) |

Layouts: with the BW5 container base image (detected by `/scripts/start.sh` and `/scripts/artifactshandler.sh`) what the start-up scripts do is replayed before checking; with a standard TIBCO installation under `/opt/tibco` the products are read as installed. Only presence is checked, not versions. The Java runtime classes are read from the image JRE when the JVM running Maven is at least as recent as it; otherwise the JVM running Maven is used and the report says so.

### Examples

```bash
# Local image plus the contributions the container will receive
mvn bw5:check-image \
  -Dbw5.imageCheck.image=my-bw5-base:1.0 \
  -Dbw5.imageCheck.contribsDir=/data/contribs

# Image exported by the pipeline, JSON report, do not fail the build
mvn bw5:check-image \
  -Dbw5.imageCheck.imageArchive=target/base-image.tar \
  -Dbw5.imageCheck.jsonReport=target/image-check.json \
  -Dbw5.imageCheck.failOnError=false
```

To run it with the build, bind it in the project `pom.xml`:

```xml
<execution>
  <id>check-image</id>
  <goals><goal>check-image</goal></goals>
  <configuration>
    <image>my-bw5-base:1.0</image>
    <contribZips>
      <contribZip>/data/contribs/adadb_7.3.2.zip</contribZip>
    </contribZips>
  </configuration>
</execution>
```

---

## `deploy-config`

Generates or refreshes deployment configuration files by applying environment-specific global variable overrides. Implements a two-level override model: global (applies to every module in the build) and per-project.

**Files generated** (under `target/`):
- `deploy.xml` — AppManage-native format (global variables + `<repoInstances>`). The `<services>` block is only produced by `bwear` (it needs the assembled PARs), so `deploy-config` writes it without services.
- `deploy.properties` — flat key=value format (global variables)
- `values.yaml` — for Helm / Kubernetes deployments (BW5 Platform)
- `values-standalone.yaml` — for the `bw5-app` Helm chart of BW5 Containers. Its `appConfig.adapterApp` is read from the `-services.properties` of a prior `bwear` run; without one it is left commented out.

This goal re-merges **global variables** only. When `servicePropertiesFile`, `globalServicePropertiesFile` (or `bw5.service.*`) is set, it additionally re-applies those overrides onto the `-services.properties` produced by a prior `bwear` run (run `package` first).

> **When to use:** To regenerate deployment configuration for a specific environment without rebuilding the entire EAR, or as an automated pre-deployment step.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `globalPropertiesFile` | `bw5.deployConfig.globalPropertiesFile` | — | `.properties` file with overrides applied to all modules in the build |
| `projectPropertiesFile` | `bw5.deployConfig.projectPropertiesFile` | — | `.properties` file with overrides specific to this project |
| `globalServicePropertiesFile` | `bw5.deployConfig.globalServicePropertiesFile` | — | `.properties` file with common/shared service (bindings/processes) overrides, merged at a lower priority than `servicePropertiesFile` |
| `servicePropertiesFile` | `bw5.deployConfig.servicePropertiesFile` | — | `.properties` file with per-project service (bindings/processes) overrides re-merged onto an existing `-services.properties`. Wins over `globalServicePropertiesFile` unless `projectPropertiesPrecedence=false`; also honours `bw5.service.*` |
| `projectPropertiesPrecedence` | `bw5.deployConfig.projectPropertiesPrecedence` | `true` | Which level wins when a common and a project file set the same key (global variables **and** service properties). `true` = project wins; `false` = global/common wins |
| `updateSubstVarFiles` | `bw5.deployConfig.updateSubstVarFiles` | `false` | If `true`, writes the merged values back into the project's `.substvar` source files |
| `generateDeployXml` | `bw5.deployConfig.generateDeployXml` | `true` | Generates `deploy.xml` |
| `generateProperties` | `bw5.deployConfig.generateProperties` | `true` | Generates `deploy.properties` |
| `generateValuesYaml` | `bw5.deployConfig.generateValuesYaml` | `true` | Generates `values.yaml` |
| `generateStandaloneValuesYaml` | `bw5.deployConfig.generateStandaloneValuesYaml` | `true` | Generates `values-standalone.yaml` (`bw5-app` chart of BW5 Containers) |
| `imageRepository` | `bw5.image.repository` | _(placeholder)_ | `image.repository` of `values-standalone.yaml`, as in `bwear` |
| `imageTag` | `bw5.image.tag` | _(project version)_ | `image.tag` of `values-standalone.yaml` |
| `workload` | `bw5.workload` | _(chart default)_ | `deployment` or `statefulset` in `values-standalone.yaml`, as in `bwear`. The local-state hints come from the project's own `.process` files (projlibs are not opened) |
| — | `project.package.directory` / `deploy.descriptor.final` | — | Output directory and `-deploy.xml` path when defined, as in `bwear` (fastconnect properties) |
| `skip` | `bw5.skip` | `false` | If `true`, skips the goal entirely |

### Examples

```bash
# Generate configuration for the production environment
mvn generate-resources \
  -Dbw5.deployConfig.globalPropertiesFile=envs/prod/global.properties \
  -Dbw5.deployConfig.projectPropertiesFile=envs/prod/my-process.properties

# Generate only the Helm YAML (skip XML and properties)
mvn generate-resources \
  -Dbw5.deployConfig.globalPropertiesFile=envs/k8s/global.properties \
  -Dbw5.deployConfig.generateDeployXml=false \
  -Dbw5.deployConfig.generateProperties=false
```

**Override priority for global variables** (highest to lowest):
1. `-D` properties passed on the command line (`bw5.project.*` then `bw5.global.*`)
2. `projectPropertiesFile` (module-specific)
3. `globalPropertiesFile` (build-wide)
4. Default values in the project's `.substvar` files

**Override priority for service properties** (highest to lowest):
1. `bw5.service.*` properties passed on the command line
2. `servicePropertiesFile` (per-project)
3. `globalServicePropertiesFile` (common/shared)
4. Generated service defaults

Set `bw5.deployConfig.projectPropertiesPrecedence=false` to flip levels 2 and 3 in **both** lists, so the common/global file wins over the project file. Inline `-D` overrides always keep the top priority.

---

## `site`

Generates a self-contained HTML documentation site for the BW5 project under `target/site/bw5/`. No TIBCO installation required.

**What it generates:**
- **`index.html`** — project overview: statistics, detected plugins, process list, projlib dependencies
- **One page per process** — interactive SVG flow diagram, activity table, transition table with conditions, and a 3-column data mapping visualizer (Source → Target → Value/Expression)

> **When to use:** To generate technical documentation for the project, as a build artifact in CI/CD, or to onboard new team members.

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `siteOutputDir` | `bw5.siteOutputDir` | `${project.build.directory}/site/bw5` | Output directory for the generated HTML documentation |
| `generateMarkdown` | `bw5.site.generateMarkdown` | `false` | Also generate Markdown (`index.md`, `processes/*.md`) with the same structure |
| `generatePdf` | `bw5.site.generatePdf` | `false` | Also generate `bw5-doc.pdf`: cover, table of contents, overview, one section per process (with its diagram) and per shared resource |
| `bwProjectPath` | `bw5.bwProjectPath` | `${basedir}` | Root directory of the BW5 sources |
| `skip` | `bw5.skip` | `false` | If `true`, skips the goal entirely |

### Examples

```bash
# Generate the documentation site
mvn site

# Generate to a custom directory
mvn site -Dbw5.siteOutputDir=/var/www/docs/my-project

# Invoke directly without running the full build lifecycle
mvn com.tibco.bw:bw5-maven-plugin:site
```

Open the documentation in a browser:
```bash
xdg-open target/site/bw5/index.html   # Linux
open target/site/bw5/index.html        # macOS
start target/site/bw5/index.html       # Windows
```

---

## `run`

Runs the BW5 application locally using the BW engine installed on the machine. Automatically generates a `bwengine.properties` file with the correct dependency aliases derived from the Maven project.

> **When to use:** For local testing or iterative development. **Requires TIBCO BusinessWorks 5.x installed locally.**

### Parameters

| Parameter | Maven property | Default | Required | Description |
|---|---|---|---|---|
| `tibcoHome` | `bw5.tibcoHome` | — | Yes | TIBCO installation root directory (e.g. `/opt/tibco`) |
| `bwVersion` | `bw5.bwVersion` | `5.13.0` | — | Installed BusinessWorks 5.x version string |
| `background` | `bw5.run.background` | `false` | — | If `true`, starts the engine as a background process and Maven returns immediately |
| `startupWaitSeconds` | `bw5.run.startupWaitSeconds` | `30` | — | Seconds to wait for the engine to start before reporting an error (background mode only) |
| `domainHome` | `bw5.run.domainHome` | — | — | Path to a BW domain home directory. Passed to the engine via the `-d` flag |
| `workingDir` | `bw5.run.workingDir` | `${project.build.directory}` | — | Working directory for the engine process |
| `propertiesFile` | `bw5.run.propertiesFile` | — | — | Additional `.properties` file whose entries override the auto-generated `bwengine.properties` |
| `extraArgs` | — | — | — | Additional arguments appended verbatim to the `bwengine` command line |
| `classpathMode` | `bw5.run.classpathMode` | `libDir` | — | What to add to the engine Java classpath: `libDir` (the `target/bw-lib` staging directory), `dependencies` (each resolved JAR) or `none` |
| `classpathPosition` | `bw5.run.classpathPosition` | `prepend` | — | Which TRA variable receives them: `prepend` (`CUSTOM_EXT_PREPEND_CP`, ahead of the TIBCO entries) or `append` (`CUSTOM_EXT_APPEND_CP`, behind them) |
| `projectUserHome` | `bw5.run.projectUserHome` | `false` | — | If `true`, sets `user.home` to the build directory on the engine JVM, so anything resolved against `~` stays inside `target/` |
| `disabledProcessStarters` | `bw5.run.disabledProcessStarters` | — | — | Glob patterns (`*`, `?`) of process starters / service agents to keep from starting, matched against the repository path (with or without leading slash and extension) and the starter name. Projlib processes are included under their library-relative path |
| `disabledStarterTypes` | `bw5.run.disabledStarterTypes` | — | — | Glob patterns of starter types — the `<pd:type>` (or a service agent's `<resourceType>`) and its simple name, e.g. `TimerEventSource`, `*JMS*EventSource` |
| `includeTestScope` | `bw5.run.includeTestScope` | `false` | — | If `true`, test-scoped projlibs and JARs (a BW testing framework, mocks) get aliases and join the engine classpath — in `libDir` mode staged into their own `target/bw-test-lib`, after `bw-lib`. A test-scoped projlib listed in `.designtimelibs` is aliased even without this flag, so the engine still starts |
| `skip` | `bw5.skip` | `false` | — | If `true`, skips the goal entirely |

### Generated files

Both are rewritten on every run and must not be committed:

| File | Purpose |
|---|---|
| `target/bwengine.properties` | `tibco.alias.*` entries for every projlib and JAR dependency, plus anything `propertiesFile` adds. Passed with `-p` |
| `target/.TIBCO/bwengine.tra` | Copy of the installed `bwengine.tra`, carrying the classpath and `user.home` settings above. Passed with `--propFile`, so the TIBCO installation is never modified |

> The alias names come from the project, not from the plugin. `bw5:run` launches the engine against the project source directory, so `RepoLoader` reads its `.designtimelibs` and looks up `tibco.alias.<File Alias name>` for each entry. Those names differ per project — `bw5:designer-setup` records `com.example:MyLib:1.0.0:projlib`, an entry added by hand in Designer is a file path — so the generator reads them out of the file and defines an alias for each one it can resolve, plus a filename alias as a baseline. Guessing a single format is what produced `BWENGINE-100088 "Library alias undefined"`.

> The `tibco.alias.*` entries only resolve projlib and resource references. Java classes used by Java activities and custom functions need the real JVM classpath, which is what `classpathMode` extends. It defaults to `libDir` because such a project cannot start without them — the engine throws `ClassNotFoundException` the moment a process reaches one. Set `none` to leave the installation classpath untouched.

### Examples

```bash
# Run in the foreground (Maven blocks until the engine stops)
mvn com.tibco.bw:bw5-maven-plugin:run \
  -Dbw5.tibcoHome=/opt/tibco \
  -Dbw5.bwVersion=5.13.0

# Run with the installation classpath only, ignoring the project's dependencies
mvn package com.tibco.bw:bw5-maven-plugin:run \
  -Dbw5.tibcoHome=/opt/tibco \
  -Dbw5.run.classpathMode=none

# Run in the background (Windows path)
mvn com.tibco.bw:bw5-maven-plugin:run \
  -Dbw5.tibcoHome="C:/tibco" \
  -Dbw5.run.background=true \
  -Dbw5.run.startupWaitSeconds=60

# Run with additional local property overrides
mvn com.tibco.bw:bw5-maven-plugin:run \
  -Dbw5.tibcoHome=/opt/tibco \
  -Dbw5.run.propertiesFile=local-overrides.properties
```

**Sample `local-overrides.properties`:**
```properties
# Override engine aliases or properties for local development
Adapter.JDBC.ALIAS=jdbc:oracle:thin:@localhost:1521:XE
```

---

## `designer-setup`

Downloads and stages projlib and JAR dependencies into a local folder so TIBCO Designer can resolve them, and updates the project's `.designtimelibs` file accordingly. Optionally launches TIBCO Designer after syncing.

> **When to use:** When onboarding a new developer, or after adding or updating projlib dependencies and Designer stops resolving references. Only needs to be run once (or when dependencies change).

### Parameters

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `designerLibsDir` | `bw5.designerLibsDir` | `${basedir}/.designer-libs` | Folder where projlibs and JARs are copied for Designer |
| `designtimeLibsDir` | `bw5.designtimeLibsDir` | _(auto-detected)_ | Path to the BW source directory where the `.designtimelibs` file is updated |
| `force` | `bw5.designerSetup.force` | `false` | If `true`, always overwrites staged files even if they appear up to date |
| `launchDesigner` | `bw5.designerSetup.launchDesigner` | `false` | If `true`, launches TIBCO Designer after staging |
| `projectUserDir` | `bw5.designerSetup.projectUserDir` | `false` | If `true`, the generated `designer.tra` also sets `user.dir` to the build directory. Off by default: the installed file sets it to `%DESIGNER_HOME%`, which Designer uses to resolve relative paths |
| `includeTestScope` | `bw5.designerSetup.includeTestScope` | `false` | If `true`, test-scoped projlibs and JARs are staged too, so Designer can open test processes that use a testing framework. Its File Alias stays in `.designtimelibs` afterwards; keep the flag on for Designer to keep resolving it |
| `tibcoHome` | `bw5.tibcoHome` | — | TIBCO installation root directory. Required only when `launchDesigner=true` |
| `skip` | `bw5.skip` | `false` | If `true`, skips the goal entirely |

### Generated files

| File | Purpose |
|---|---|
| `.designtimelibs` *(in the BW sources)* | projlib entries in Maven coordinate form (`groupId:artifactId:version:type`), which is what Designer reads |
| `target/.TIBCO/Designer5.prefs` | `filealias` entries for every staged dependency, so projlib and resource references resolve |
| `target/.TIBCO/designer.tra` | Copy of the installed `designer.tra` with the staged JARs on `tibco.env.CUSTOM_CP_EXT` (the design-time Java classpath, which clears `BW-JAVA-100017` errors) and `user.home` pointed at `target/` so the prefs file above is the one Designer reads. Passed with `--propFile`; the installation is never modified |

> Generating `designer.tra` requires a local TIBCO installation so the base file can be found. Staging, `.designtimelibs` and `Designer5.prefs` work without one.
>
> The alias format here is the Maven coordinate form. That name is not only a lookup key for Designer — it is also what the engine asks for at runtime, because `bw5:run` reads the same `.designtimelibs` to build its aliases. Changing the format here changes what `bw5:run` must define, and breaks every project already set up with the old one until it is re-run.

### Examples

```bash
# Sync dependencies for Designer
mvn com.tibco.bw:bw5-maven-plugin:designer-setup

# Sync and launch Designer immediately
mvn com.tibco.bw:bw5-maven-plugin:designer-setup \
  -Dbw5.designerSetup.launchDesigner=true \
  -Dbw5.tibcoHome=/opt/tibco

# Force a full re-sync (useful after version upgrades)
mvn com.tibco.bw:bw5-maven-plugin:designer-setup \
  -Dbw5.designerSetup.force=true
```

The plugin automatically adds `.designer-libs` to `.gitignore` so staged files are not committed to source control.

---

## Build lifecycle goals

These goals run automatically as part of the Maven lifecycle (`mvn package`, `mvn install`, etc.) and do not normally need to be invoked directly. They are documented here for reference.

### `initialize`

Prepares the build environment: validates that the BW5 project directory exists and creates the working directories under `target/` (`bw-src`, `bw-lib`, `generated-sources/bw-java`, `bw-classes`).

- **Phase:** `initialize`
- **Direct invocation:** `mvn initialize`

---

### `copy-bw-sources`

Copies the BW5 project sources from the source directory to `target/bw-src`. All subsequent packaging goals operate on this copy, ensuring that the original source files are never modified during the build.

- **Phase:** `generate-sources`
- **Direct invocation:** `mvn generate-sources`

---

### `resolve-dependencies`

Downloads `projlib` and `jar` dependencies from the Maven repository and copies them to `target/bw-lib/` using the naming convention `artifactId-version.projlib` / `artifactId-version.jar`, making them accessible to the BW engine during packaging.

- **Phase:** `process-resources`
- **Direct invocation:** `mvn process-resources`

---

### `extract-java-sources`

Extracts inline Java source code from Java Code activities embedded in `.process` files and writes them as `.java` files under `target/generated-sources/bw-java/`. The standard Maven compiler plugin then compiles them during the `compile` phase.

- **Phase:** `generate-sources`
- **Direct invocation:** `mvn generate-sources`

---

### `prepare-jcf-bytecode`

Reads the compiled bytecode of Java Custom Functions (`.javaxpath` files), Base64-encodes it, and stores it as Maven project properties for the `bwear` goal to embed directly into the EAR. This is a silent no-op when no `.javaxpath` files are present in the project.

- **Phase:** `process-classes`
- **Direct invocation:** `mvn process-classes`

---

## Global parameters

These parameters are inherited by every goal in the plugin.

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `bwProjectPath` | `bw5.bwProjectPath` | `${basedir}` | Root directory of the BW5 sources |
| `archiveName` | `bw5.archiveName` | `${project.artifactId}` | Application name used in `TIBCO.xml`, `manifest-bw5.json`, and as PAR name when no `.archive` descriptor is present |
| `skip` | `bw5.skip` | `false` | Disables all plugin goals when set to `true` |

---

## Configuring the plugin in `pom.xml`

Instead of passing parameters on the command line every time, set them permanently in the project's `pom.xml`:

```xml
<build>
  <plugins>
    <plugin>
      <groupId>com.tibco.bw</groupId>
      <artifactId>bw5-maven-plugin</artifactId>
      <version>1.0.0-SNAPSHOT</version>
      <extensions>true</extensions>
      <configuration>
        <!-- BW5 source directory, if it differs from basedir -->
        <bwProjectPath>${basedir}/src/main/bw</bwProjectPath>

        <!-- Deployment configuration -->
        <globalPropertiesFile>${project.basedir}/config/global.properties</globalPropertiesFile>
        <!-- Two-level service overrides: common file + per-project file (project wins by default) -->
        <globalServicePropertiesFile>${project.basedir}/../config/common-services.properties</globalServicePropertiesFile>
        <servicePropertiesFile>${project.basedir}/config/service.properties</servicePropertiesFile>
        <generateValuesYaml>true</generateValuesYaml>

        <!-- Documentation site -->
        <siteOutputDir>${project.build.directory}/site/bw5</siteOutputDir>
      </configuration>
    </plugin>
  </plugins>
</build>
```

---

## Typical build flow

```
mvn init            →  Generate pom.xml (first time only)
        ↓
mvn package         →  initialize → copy-bw-sources → resolve-dependencies
                        → extract-java-sources → compile → prepare-jcf-bytecode
                        → bwear  (or bw5module for libraries)
        ↓
mvn verify          →  validate (checks structure and integrity)
        ↓
mvn install         →  Installs the EAR / projlib in the local repository
        ↓
mvn site            →  Generates the HTML documentation site
```
