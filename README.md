# bw5-maven-plugin

Maven plugin for **TIBCO BusinessWorks 5.x** that provides full application lifecycle management — dependency management, EAR/projlib assembly, deployment config generation, and documentation — **without requiring any TIBCO tools installed on the build machine**.

> **Requires:** Java 11+, Maven 3.6.3+ (tested through Maven 4.0.0).

> **Maven 4 note:** Maven 4 requires every project to declare its root. If you build with Maven 4,
> mark the root module — add a `.mvn/` directory at the repository root, or `root="true"` on the
> root `<project>` — otherwise Maven 4 fails early (in its own compiler plugin) before this plugin's
> goals run. This is a Maven 4 requirement, not specific to this plugin.

---

## Table of Contents

1. [Quick Start](#quick-start)
2. [Packaging Types](#packaging-types)
3. [Build Lifecycle](#build-lifecycle)
4. [Project Layout](#project-layout)
5. [Goals Reference](#goals-reference)
   - [bw5:init](#bw5init)
   - [bw5:bwear](#bw5bwear)
   - [bw5:bw5module](#bw5bw5module)
   - [bw5:deploy-config](#bw5deploy-config)
   - [bw5:ear-config](#bw5ear-config)
   - [bw5:designer-setup](#bw5designer-setup)
   - [bw5:run](#bw5run)
   - [bw5:site](#bw5site)
6. [Dependency Management](#dependency-management)
7. [Property Override Model](#property-override-model)
8. [Archive Descriptor Support](#archive-descriptor-support)
9. [LibBuilder Descriptor Support](#libbuilder-descriptor-support)
10. [Static Analysis & Vulnerability Scanning](#static-analysis--vulnerability-scanning)
11. [Configuration Reference](#configuration-reference)

---

## Quick Start

### Application (EAR)

```xml
<!-- pom.xml — place alongside your BW project files -->
<project>
    <groupId>com.example</groupId>
    <artifactId>my-bw5-app</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <packaging>bwear</packaging>

    <build>
        <plugins>
            <plugin>
                <groupId>com.tibco.bw</groupId>
                <artifactId>bw5-maven-plugin</artifactId>
                <version>1.0.0-SNAPSHOT</version>
                <extensions>true</extensions>
            </plugin>
        </plugins>
    </build>
</project>
```

```bash
mvn package   # → target/my-bw5-app-1.0.0-SNAPSHOT.ear
              #   target/my-bw5-app-1.0.0-SNAPSHOT-deploy.xml
              #   target/my-bw5-app-1.0.0-SNAPSHOT-deploy.properties
              #   target/my-bw5-app-1.0.0-SNAPSHOT-services.properties
              #   target/my-bw5-app-1.0.0-SNAPSHOT-values.yaml
              #   target/my-bw5-app-1.0.0-SNAPSHOT-values-standalone.yaml
mvn install   # → local Maven repository
mvn deploy    # → remote repository (Nexus/Artifactory)
```

### Library (projlib)

```xml
<packaging>projlib</packaging>
```

```bash
mvn package   # → target/my-bw5-lib-1.0.0-SNAPSHOT.projlib
```

---

## Packaging Types

| Type | Extension | Description |
|------|-----------|-------------|
| `bwear` | `.ear` | BW5 application — PAR + SAR + TIBCO.xml |
| `projlib` | `.projlib` | BW5 reusable library |

---

## Build Lifecycle

### `bwear` packaging

| Phase | Goal | Description |
|-------|------|-------------|
| `initialize` | `bw5:initialize` | Validates BW project structure |
| `generate-sources` | `bw5:copy-bw-sources` | Copies BW sources to `target/bw-src` |
| `generate-sources` | `bw5:extract-java-sources` | Extracts Java Code activities to `target/generated-sources/bw-java` |
| `process-resources` | `bw5:resolve-dependencies` | Copies projlib/JAR deps to `target/bw-lib` |
| `compile` | `maven-compiler-plugin:compile` | Compiles extracted Java sources |
| `package` | `bw5:bwear` | Assembles EAR + generates deploy configs |
| `install` | standard | Installs to local Maven repository |
| `deploy` | standard | Deploys to remote Maven repository |

### `projlib` packaging

| Phase | Goal | Description |
|-------|------|-------------|
| `initialize` | `bw5:initialize` | Validates BW project structure |
| `generate-sources` | `bw5:copy-bw-sources`, `bw5:extract-java-sources` | Source preparation |
| `process-resources` | `bw5:resolve-dependencies` | Resolves dependencies |
| `compile` | `maven-compiler-plugin:compile` | Compiles Java sources |
| `package` | `bw5:bw5module` | Assembles `.projlib` |
| `install` / `deploy` | standard | Publishes artifact |

---

## Project Layout

The default layout places `pom.xml` at the root of the BW project — matching how TIBCO Designer organises projects on disk:

```
my-bw5-app/
├── pom.xml
├── .folder
├── defaultVars/
│   └── defaultVars.substvar
├── SharedResources/
│   ├── Connections/
│   └── Schemas/
└── Services/
    ├── StartProcess.process
    └── SubProcess.process
```

If you prefer the Maven source layout, set `bwProjectPath`:

```xml
<configuration>
    <bwProjectPath>${basedir}/src/main/bw</bwProjectPath>
</configuration>
```

### Sources below the module root (auto-detection)

When the `pom.xml` lives **above** the BW project — a common convention is
`src/main/tibco/<name>` or `src/main/bw` — you don't have to set `bwProjectPath`.
If `bwProjectPath` (default `${basedir}`) is not itself a BW project, the plugin
auto-detects the nearest sub-directory that **is** one (identified by its
`vcrepo.dat` file) and every goal — build, `validate`, `run`, `site` and
`designer-setup` (which also opens Designer on that folder) — operates on it:

```
my-bw5-app/
├── pom.xml
└── src/main/tibco/
    └── MyApp/            ← auto-detected (contains vcrepo.dat)
        ├── vcrepo.dat
        ├── defaultVars/
        └── Services/
```

Auto-detection is a safe no-op when `bwProjectPath` already points at a BW project
root; set `bwProjectPath` explicitly to override it.

---

## Goals Reference

### bw5:init

Generates an initial `pom.xml` for an existing BW5 project or library directory. Run it **once per project** after the first checkout, before running any other Maven goal.

**Detection logic:**

| Found in project dir | Packaging |
|----------------------|-----------|
| `*.archive` file | `bwear` |
| `*.libbuilder` file (root or `Library/` subdir) | `projlib` |
| Neither | Error |

**What it produces:**

- `pom.xml` with the correct `<packaging>`, Maven coordinates, plugin block
- Commented-out `<dependency>` stubs for each entry in `.designtimelibs` (if present), with `TODO` placeholders for the groupId and version

```bash
# Minimum — groupId is required, everything else is auto-detected
mvn com.tibco.bw:bw5-maven-plugin:1.0.0-SNAPSHOT:init -DgroupId=com.example

# Override artifact coordinates
mvn com.tibco.bw:bw5-maven-plugin:1.0.0-SNAPSHOT:init \
    -DgroupId=com.example \
    -DartifactId=my-service \
    -Dversion=2.0.0-SNAPSHOT

# Overwrite an existing pom.xml — re-supply ALL coordinates explicitly
mvn com.tibco.bw:bw5-maven-plugin:1.0.0-SNAPSHOT:init \
    -DgroupId=com.example \
    -DartifactId=my-service \
    -Dversion=2.0.0-SNAPSHOT \
    -Dbw5.init.force=true
```

> **Warning — `force=true` rewrites from scratch.** The existing `pom.xml` is not read. Any coordinate not explicitly supplied via `-D` is re-derived from the descriptor file name (`artifactId`) or reset to its default (`version` → `1.0.0-SNAPSHOT`). Once a `pom.xml` exists, prefer editing it directly rather than re-running this goal.

**Example output for an EAR project:**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project ...>
    <groupId>com.example</groupId>
    <artifactId>myapp</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <packaging>bwear</packaging>

    <!--
        Projlib dependencies detected from .designtimelibs.
        Replace the TODO placeholders with real Maven coordinates,
        then run 'mvn bw5:designer-setup' to stage them for Designer.
    -->
    <!--
    <dependencies>
        <dependency>
            <groupId>TODO</groupId>
            <artifactId>FrameworkCommon</artifactId>
            <version>TODO</version>
            <type>projlib</type>
        </dependency>
    </dependencies>
    -->

    <build>
        <plugins>
            <plugin>
                <groupId>com.tibco.bw</groupId>
                <artifactId>bw5-maven-plugin</artifactId>
                <version>1.0.0-SNAPSHOT</version>
                <extensions>true</extensions>
            </plugin>
        </plugins>
    </build>
</project>
```

**Key parameters:**

| Parameter | Property | Default | Description |
|-----------|----------|---------|-------------|
| `groupId` | `groupId` | *(required)* | Maven groupId |
| `artifactId` | `artifactId` | auto-detected from descriptor | Maven artifactId |
| `version` | `version` | `1.0.0-SNAPSHOT` | Maven version |
| `projectDir` | `bw5.init.projectDir` | `${basedir}` | BW5 project directory to scan |
| `force` | `bw5.init.force` | `false` | Overwrite existing `pom.xml`. Rewrites from scratch — see warning above. |

**Typical workflow after `bw5:init`:**

```bash
# 1. Generate pom.xml
mvn com.tibco.bw:bw5-maven-plugin:1.0.0-SNAPSHOT:init -DgroupId=com.example

# 2. Fill in real Maven coordinates in the commented-out <dependencies>
#    (edit pom.xml manually)

# 3. Stage dependencies for Designer
mvn bw5:designer-setup

# 4. Build
mvn package
```

---

### bw5:bwear

Assembles the BW5 Enterprise Archive. Runs automatically during `mvn package` for `bwear` projects.

**What it produces:**

```
target/
├── my-app-1.0.0-SNAPSHOT.ear         ← EAR (PAR + SAR + TIBCO.xml)
├── my-app-1.0.0-SNAPSHOT-deploy.xml  ← AppManage XML (global vars + repoInstances + services)
├── my-app-1.0.0-SNAPSHOT-deploy.properties     ← Flat key=value (global variables)
├── my-app-1.0.0-SNAPSHOT-services.properties   ← Flat key=value (bindings/processes)
├── my-app-1.0.0-SNAPSHOT-values.yaml            ← Helm values for BW5 Platform (Kubernetes)
└── my-app-1.0.0-SNAPSHOT-values-standalone.yaml ← Helm values for the bw5-app chart (BW5 Containers)
```

**Output location (fastconnect-compatible).** When the build defines `project.package.directory`,
the EAR and these files are written there instead of `target/`; when it defines
`deploy.descriptor.final`, the `-deploy.xml` is written to that path under that name. Both are the
properties poms written for the fastconnect plugin already set (for example a `deploy-qa` profile
with `<deploy.descriptor.final>${project.package.directory}/${project.build.finalName}-qa-final.xml</deploy.descriptor.final>`).
A `${project.package.directory}` left unresolved in `deploy.descriptor.final` is taken as the
effective output directory. Neither set, nothing changes. Intermediate files (`bw-src`, `bw-lib`,
`bw5-assembly`, …) always stay in `target/`. The same applies to `bw5:deploy-config`.

The `-values-standalone.yaml` is a values file for the `bw5-app` chart of BW5 Containers
(standalone Kubernetes deployment). That chart's schema only accepts its own keys, so it holds
`appConfig` (`appName`, `appVersion`, and `adapterApp` set from whether the EAR ships an adapter
archive) plus the global variables as flat `appProps` (ConfigMap) and `appSecrets` (Secret, for
password variables), with the same key encoding as `-values.yaml` (`/` → `__SlAsH__`, …).
`Deployment` and `Domain` are left out, as the container sets them. A variable whose encoded name
is still not a valid ConfigMap key (a space, for instance) is written commented out, with a
warning. It also holds the application `image`: `repository` comes from `bw5.image.repository`
and, when that is not set, is the placeholder `registry.example.com/apps/<artifactId>`, flagged
`CHANGE ME`; `tag` comes from `bw5.image.tag`, else the project version. Both properties work for
`bwear` and `deploy-config`, and `--set image.repository=...` still overrides them at install time.

`-Dbw5.workload=statefulset` (or `deployment`) writes the chart's `workload`; with `statefulset`
the file also gets the `statefulset` block with the chart defaults and an empty
`volumeClaimTemplates` flagged `CHANGE ME` (it cannot be changed once the StatefulSet exists).
Unset, the chart default (a Deployment) applies. Processes that keep state on the pod's disk —
Checkpoint activities (local file checkpoint repository unless a database one is configured) and
File Poller starters (the polled directory must be on a volume) — are listed as comments in the
file and as a build warning pointing at `statefulset`. They are hints only: the workload is never
chosen for you. `bwear` looks at every packaged process, projlibs included; `deploy-config` at
the project's own `.process` files.

```bash
mvn package -Dbw5.image.repository=registry.example.com/apps/my-app -Dbw5.image.tag=1.0.0
helm install my-app <bw5-containers>/charts/bw5-app -f target/my-app-1.0.0-SNAPSHOT-values-standalone.yaml
```

The `-deploy.xml` is written in the native AppManage format (`appmanage -exportConfig` /
`-setDeployConfig`): a root `<application>` element with the Global Variables, a `<repoInstances>`
section and a `<services>` section (one `<bw>` per PAR — bindings, runtime variables, engine
properties and processes) generated as a single-binding export template. The `-services.properties`
file is that same `<services>` section in flat `key=value` form.

Which global variables appear where follows the two Designer checkboxes stored in the `.substvar`
files, exactly as AppManage does it:

| Block | Contents |
|---|---|
| top-level `<NVPairs name="Global Variables">` | GVs with `deploymentSettable=true`, minus the predefined `Deployment`/`Domain` (BW assigns those from the deployment and domain names) |
| per-service `<NVPairs name="Runtime Variables">` | GVs with `serviceSettable=true` |

The two flags are independent: a GV that is deployment-fixed but service-settable appears only in
the per-service block. Design-time constants (`deploymentSettable=false`) are shipped inside the EAR
and are not part of the deployment config. The flat `-deploy.properties` file is a different
artifact — it lists **all** global variables for container-style injection.

Both the XML `<services>` block and `-services.properties` are rendered from the **same**
`bw[<par>]/...` map, so any [service override](#property-override-model)
(`globalServicePropertiesFile` / `servicePropertiesFile` / `bw5.service.*`) is applied to the
`<services>` block of the `-deploy.xml` and the `-services.properties` identically — just like an
`appmanage` deploy-config merge.

**EAR structure:**

```
my-app-1.0.0-SNAPSHOT.ear
├── TIBCO.xml                 ← EAR descriptor (FileAliases, GlobalVars, Modules)
├── Process Archive.par       ← Process Archive (named after the .archive processArchive, if present)
│   ├── TIBCO.xml             ← PAR descriptor (BwBPConfigurations, EXTERNAL_DEPENDENCIES)
│   └── **/*.process
└── Shared Archive.sar        ← Shared resources (connections, schemas, variables)
```

**Key parameters:**

| Parameter | Property | Default | Description |
|-----------|----------|---------|-------------|
| `bwProjectPath` | `bw5.bwProjectPath` | `${basedir}` | Root of BW project sources |
| `archiveName` | `bw5.archiveName` | `${project.artifactId}` | PAR name within EAR |
| `sharedArchiveName` | `bw5.sharedArchiveName` | `Shared Archive` | SAR name |
| `includeSharedArchive` | `bw5.includeSharedArchive` | `true` | Include SAR in EAR |
| `earOnly` | `bw5.earOnly` | `false` | Skip deploy config generation |
| `generateDeployXml` | `bw5.generateDeployXml` | `true` | Generate `-deploy.xml` (AppManage global vars + repoInstances + services) |
| `generateProperties` | `bw5.generateProperties` | `true` | Generate `-deploy.properties` (global variables) |
| `generateServicesProperties` | `bw5.generateServicesProperties` | `true` | Generate `-services.properties` (bindings/processes) |
| `generateValuesYaml` | `bw5.generateValuesYaml` | `true` | Generate `-values.yaml` (BW5 Platform) |
| `generateStandaloneValuesYaml` | `bw5.generateStandaloneValuesYaml` | `true` | Generate `-values-standalone.yaml` (`bw5-app` chart of BW5 Containers) |
| `imageRepository` | `bw5.image.repository` | _(placeholder)_ | `image.repository` of `-values-standalone.yaml`; unset, `registry.example.com/apps/<artifactId>` flagged `CHANGE ME` |
| `imageTag` | `bw5.image.tag` | _(project version)_ | `image.tag` of `-values-standalone.yaml` |
| `workload` | `bw5.workload` | _(chart default)_ | `deployment` or `statefulset` in `-values-standalone.yaml`; `statefulset` adds the `statefulset` block to fill in |
| `archiveDescriptorFile` | `bw5.archiveDescriptorFile` | _(auto-detected)_ | TIBCO `.archive` descriptor. When not set, the plugin scans the project **recursively** for a `*.archive` file (typically under `Deployment/`), skipping `target/`, `.git`, `.svn` |
| `servicePropertiesFile` | `bw5.deployConfig.servicePropertiesFile` | — | Per-project service overrides (`bw[<par>]/...` keys) merged into `-services.properties`. Takes precedence over `globalServicePropertiesFile` (unless `projectPropertiesPrecedence=false`). Also honours `bw5.service.*` |
| `globalServicePropertiesFile` | `bw5.deployConfig.globalServicePropertiesFile` | — | Common/shared service overrides (`bw[<par>]/...` keys) merged at a lower priority than `servicePropertiesFile`. Mirrors the two-level model of `globalPropertiesFile`/`projectPropertiesFile` for service properties |
| `deployDescription` | `bw5.deploy.description` | _(empty)_ | Value for the application `<description>` in `-deploy.xml`. Legacy `-Ddeploy.description` is also honoured |
| `deployContact` | `bw5.deploy.contact` | _(empty)_ | Value for the application `<contact>` in `-deploy.xml`. Legacy `-Ddeploy.contact` is also honoured |
| `skipManifest` | `bw5.skipManifest` | `false` | If `true`, skips generating `manifest-bw5.json` |
| `includeFolderMetadata` | `bw5.includeFolderMetadata` | `false` | **Deprecated, ignored.** `.folder` files are packaged as `buildear` does: only those holding adapter metadata |
| `copybookEncoding` | `bw5.copybookEncoding` | `ISO-8859-1` | Charset used to read raw (non-XML) `.cpy` copybooks when wrapping them into shared-resource XML |
| `extraEngineProperties` | `bw5.extraEngineProperties` | — | Extra BW engine properties (`name=value`) appended to each PAR's **Adapter SDK Properties** block. See [Extra engine properties](#extra-engine-properties) below |
| `adapterVersions` | _(pom only)_ | _(from descriptor / install)_ | Per-adapter-type SDK version overrides for the AAR. See [Adapter versions](#adapter-versions) below |
| `globalPropertiesFile` | `bw5.deployConfig.globalPropertiesFile` | — | Global property overrides |
| `projectPropertiesFile` | `bw5.deployConfig.projectPropertiesFile` | — | Project-specific overrides |
| `projectPropertiesPrecedence` | `bw5.deployConfig.projectPropertiesPrecedence` | `true` | Which level wins when both a common and a project file set the same key (global variables **and** service properties). `true` = project wins; `false` = global/common wins |
| `skip` | `bw5.skip` | `false` | Skip goal |

#### Extra engine properties

Some TIBCO palettes/hotfixes expose behaviour toggles as **BW engine properties** that an administrator
normally adds to the engine's `com/tibco/deployment/bwengine.xml`. `buildear` reads them from that file
and stamps them into every PAR's *Adapter SDK Properties* block — together with a `java.property.<name>`
twin that turns them into JVM `-D` system properties at runtime.

A concrete example is the REST/JSON plugin's `com.tibco.plugin.restjson.escape.unicodeInText` (defect
REST-1803): it is read at runtime via `Boolean.getBoolean(...)`, so it only takes effect when its
`java.property.` twin is present. These properties are environment/config-driven and **not derivable from
the project**, so the plugin does not emit them by default (that would diverge from EARs built without
them). Enable them explicitly with `extraEngineProperties`:

```xml
<plugin>
  <groupId>com.tibco.bw</groupId>
  <artifactId>bw5-maven-plugin</artifactId>
  <configuration>
    <extraEngineProperties>
      <property>com.tibco.plugin.restjson.escape.unicodeInText=true</property>
    </extraEngineProperties>
  </configuration>
</plugin>
```

For each `name=value` entry the plugin emits the property **and** its `java.property.<name>` twin
(unless the name already starts with `java.property.`), matching `buildear`. Command-line form:

```bash
mvn package -Dbw5.extraEngineProperties=com.tibco.plugin.restjson.escape.unicodeInText=true
```

#### Adapter versions

Each AAR stamps the adapter SDK version into `minimumComponentSoftwareVersion` / `configVersion`.
The version is resolved with this precedence (highest first):

1. `adapterVersions` pom override for the adapter type;
2. the `.archive` descriptor's `<sdkVersion>` for that adapter (`<adapterArchive>` entry);
3. the version detected from the local TIBCO install (`/opt/tibco/adapter/<type>/<version>`);
4. a built-in default.

Because a project can use several adapters of **different types and versions**, the override is a map
keyed by adapter type (its component-software name / instance-file extension, e.g. `adas400`, `adr3`,
`adb`, `adldap`). Give a full 4-part version:

```xml
<plugin>
  <groupId>com.tibco.bw</groupId>
  <artifactId>bw5-maven-plugin</artifactId>
  <configuration>
    <adapterVersions>
      <adas400>6.3.0.0</adas400>
      <adr3>7.3.2.0</adr3>
    </adapterVersions>
  </configuration>
</plugin>
```

Normally you don't need this — the descriptor's `<sdkVersion>` is honoured automatically. Use it when the
descriptor is absent/auto-discovered or to force a specific version (e.g. when the locally installed
adapter version differs from the target runtime).

**Examples:**

```bash
# Standard build
mvn package

# EAR only, no deploy configs
mvn package -Dbw5.earOnly=true

# Build with environment-specific properties
mvn package -Dbw5.deployConfig.globalPropertiesFile=/etc/bw5/prod.properties

# Override individual variables
mvn package -Dbw5.project.JmsHost=mq.prod.example.com

# Enable a palette engine property (REST/JSON unicode escaping)
mvn package -Dbw5.extraEngineProperties=com.tibco.plugin.restjson.escape.unicodeInText=true
```

---

### bw5:bw5module

Assembles the BW5 projlib archive. Runs automatically during `mvn package` for `projlib` projects.

**What it produces:**

```
target/my-lib-1.0.0-SNAPSHOT.projlib
```

The projlib is a ZIP archive containing all BW project files with a `library.manifest` entry containing Maven GAV metadata. When a `.libbuilder` descriptor is present, the resources listed in it are included together with every project resource they reference (subprocesses, schemas, shared resources, transitively) and the project's custom XPath functions — the same project resources TIBCO Designer's `buildlibrary` packages.

**Key parameters:**

| Parameter | Property | Default | Description |
|-----------|----------|---------|-------------|
| `bwProjectPath` | `bw5.bwProjectPath` | `${basedir}` | Root of BW project sources |
| `libBuilderFile` | `bw5.libBuilderFile` | auto-detect | TIBCO `.libbuilder` descriptor |
| `skip` | `bw5.skip` | `false` | Skip goal |

---

### bw5:deploy-config

Generates deployment configuration files from the project's substitution variables, applying environment-specific overrides. Use this when you need to regenerate configs without rebuilding the EAR (the same logic also runs automatically inside `bw5:bwear`).

```bash
# Regenerate configs with production properties
mvn bw5:deploy-config -Dbw5.deployConfig.projectPropertiesFile=config/prod.properties

# Override a single variable
mvn bw5:deploy-config -Dbw5.project.AppQueueName=PROD.ORDERS.IN

# Update .substvar source files with merged values
mvn bw5:deploy-config -Dbw5.deployConfig.updateSubstVarFiles=true \
    -Dbw5.deployConfig.projectPropertiesFile=config/uat.properties

# Re-apply service (bindings/processes) overrides onto an existing -services.properties
# (a common file plus a project file; the project file wins by default)
mvn bw5:deploy-config \
    -Dbw5.deployConfig.globalServicePropertiesFile=config/common-services.properties \
    -Dbw5.deployConfig.servicePropertiesFile=config/prod-services.properties
```

This goal re-merges **global variables** only; it does not assemble the EAR, so the `-deploy.xml`
it writes has no `<services>` block (that comes from `bw5:bwear`). When `servicePropertiesFile`,
`globalServicePropertiesFile` (or `bw5.service.*`) is set, it re-merges those overrides onto the
`-services.properties` produced by a prior `bw5:bwear` run — run `package` first.

See [Property Override Model](#property-override-model) for full details.

---

### bw5:ear-config

Generates the deployment files from an EAR that is already built — by `buildear`, TIBCO Designer
or `bw5:bwear` — with **no Maven project**: run it in any directory, no `pom.xml` needed.

```bash
mvn com.tibco.bw:bw5-maven-plugin:ear-config -Dbw5.ear=MyApp-1.2.0.ear

# With the environment's overrides, written where a fastconnect-style job expects them
mvn com.tibco.bw:bw5-maven-plugin:ear-config -Dbw5.ear=MyApp-1.2.0.ear \
    -Dbw5.deployConfig.projectPropertiesFile=config/qa/MyApp-gv.properties \
    -Dbw5.deployConfig.servicePropertiesFile=config/qa/MyApp-service.properties \
    -Dproject.package.directory=target/package \
    -Ddeploy.descriptor.final=target/package/MyApp-1.2.0-qa-final.xml
```

It writes the same files as `bw5:bwear` (`-deploy.xml`, `-deploy.properties`,
`-services.properties`, `-values.yaml`, `-values-standalone.yaml`) to `target/`, named after the
EAR file, and takes the same properties: the `bw5.generate*` switches, the
[property override model](#property-override-model) (`bw5.deployConfig.*`, `bw5.global.*`,
`bw5.project.*`, `bw5.service.*`), `bw5.deploy.description`/`contact`, `bw5.image.*`,
`bw5.workload`, `project.package.directory` and `deploy.descriptor.final`.

The model is read from the EAR's deployment descriptors, as AppManage does when it exports a
configuration from an EAR: the global variables from the EAR's `TIBCO.xml`, the processes with a
starter and the runtime variables from each PAR's, the adapter type, SDK properties and runtime
variables from each AAR's, with the services in the EAR's module order. The local-state hints of
the `-values-standalone.yaml` come from the processes inside the PARs.

| Parameter | Maven property | Default | Description |
|---|---|---|---|
| `ear` | `bw5.ear` | — (required) | The EAR to read |
| `finalName` | `bw5.ear.finalName` | _(EAR file name)_ | Base name of the generated files |
| `appVersion` | `bw5.ear.appVersion` | _(from the file name)_ | Version in the files' headers and default image tag: what follows `<application>-` in the EAR file name (`MyApp-1.2.0.ear` → `1.2.0`), otherwise `1.0.0` |
| `currentValues` | `bw5.ear.currentValues` | _(none)_ | XML exported by AppManage from the Administrator (the application configuration). Its global variable values replace the EAR's in every generated file; variables it lacks keep the EAR's value, and a password it has empty keeps the EAR's too. Explicit `bw5.deployConfig.*` / `bw5.global.*` overrides still win |

---

### bw5:designer-setup

Downloads and stages projlib/JAR dependencies for use with TIBCO Designer. Run once after checkout (or whenever dependencies change) before opening the project in Designer.

```bash
# Stage dependencies for Designer
mvn bw5:designer-setup

# Stage and open Designer
mvn bw5:designer-setup -Dbw5.designerSetup.launchDesigner=true

# Force re-copy of all dependencies
mvn bw5:designer-setup -Dbw5.designerSetup.force=true
```

**What it does:**

1. Resolves all `projlib` and `jar` dependencies from the Maven repository
2. Copies them to `${project.build.directory}/designer-libs/`
3. Updates `.designtimelibs` in the BW project (projlib entries, TIBCO Designer format), dropping any stale version-duplicate entries
4. Generates `target/.TIBCO/Designer5.prefs` with `filealias` entries for every staged dependency (so projlib/resource references resolve)
5. Generates `target/.TIBCO/designer.tra` — a copy of the installed `designer.tra` with two changes. The staged JARs are prepended to `tibco.env.CUSTOM_CP_EXT`, so the Java classes used by Java activities (e.g. `*InterfacesJLib`) are on the design-time classpath; this is what clears `BW-JAVA-100017 ... ClassNotFoundException` validation errors. And `java.property.user.home` is pointed at `target/`, so Designer reads the generated `Designer5.prefs` from step 4 rather than `~/.TIBCO/Designer5.prefs` — including when you start Designer yourself with `--propFile`. The generic installation `designer.tra` is never modified.
6. Optionally launches TIBCO Designer on the project directory with `--propFile target/.TIBCO/designer.tra` and `-Duser.home` pointed at `target/`, so it uses the generated prefs and classpath

> **Note:** generating `designer.tra` (step 5) and launching (step 6) require a local TIBCO installation (`tibcoHome`/`TIBCO_HOME`) so the base `designer.tra` can be located. Staging and the `.designtimelibs`/`Designer5.prefs` files (steps 1–4) work without it.

**Key parameters:**

| Parameter | Property | Default | Description |
|-----------|----------|---------|-------------|
| `designerLibsDir` | `bw5.designerLibsDir` | `${basedir}/.designer-libs` | Staging directory |
| `force` | `bw5.designerSetup.force` | `false` | Force re-copy of all deps |
| `launchDesigner` | `bw5.designerSetup.launchDesigner` | `false` | Open Designer after staging |
| `projectUserDir` | `bw5.designerSetup.projectUserDir` | `false` | Also set `user.dir` to `target/` in the generated `designer.tra` |
| `includeTestScope` | `bw5.designerSetup.includeTestScope` | `false` | Also stage test-scoped projlibs and JARs (e.g. a BW testing framework) for Designer |
| `tibcoHome` | `bw5.tibcoHome` | `$TIBCO_HOME` | TIBCO installation root |

> `projectUserDir` is off by default on purpose: the installed `designer.tra` sets `user.dir` to `%DESIGNER_HOME%`, which TIBCO documents as the application's default user directory, and overriding it changes how Designer resolves *every* relative path. Only `user.home` is needed for the preferences redirection.

**Add to `.gitignore`:**

```
.designer-libs/
```

---

### bw5:run

Starts a BW5 engine locally for developer testing. Requires a local TIBCO installation.

Configure `tibco.Home` in `~/.m2/settings.xml` to avoid polluting the project POM:

```xml
<!-- ~/.m2/settings.xml -->
<profiles>
    <profile>
        <id>tibco-local</id>
        <activation><activeByDefault>true</activeByDefault></activation>
        <properties>
            <bw5.tibcoHome>/opt/tibco</bw5.tibcoHome>
            <bw5.bwVersion>5.13.0</bw5.bwVersion>
        </properties>
    </profile>
</profiles>
```

```bash
# Build and run (foreground — blocks until engine exits)
mvn package bw5:run -Dbw5.tibcoHome=/opt/tibco

# Run in background (Maven returns after startup marker detected)
mvn package bw5:run -Dbw5.tibcoHome=/opt/tibco -Dbw5.run.background=true

# Run with additional local property overrides
mvn bw5:run -Dbw5.tibcoHome=/opt/tibco -Dbw5.run.propertiesFile=local.properties

# Run with the installation classpath only, ignoring the project's dependencies
mvn package bw5:run -Dbw5.tibcoHome=/opt/tibco -Dbw5.run.classpathMode=none
```

**Key parameters:**

| Parameter | Property | Default | Description |
|-----------|----------|---------|-------------|
| `tibcoHome` | `bw5.tibcoHome` | *(required)* | TIBCO installation root |
| `bwVersion` | `bw5.bwVersion` | `5.13.0` | BW5 version string |
| `background` | `bw5.run.background` | `false` | Run as background process |
| `startupWaitSeconds` | `bw5.run.startupWaitSeconds` | `30` | Wait time for background start |
| `domainHome` | `bw5.run.domainHome` | — | BW domain home directory; passed via `-d` flag |
| `workingDir` | `bw5.run.workingDir` | `${project.build.directory}` | Working directory for the engine process |
| `propertiesFile` | `bw5.run.propertiesFile` | — | Additional `.properties` file that overrides auto-generated `bwengine.properties` |
| `classpathMode` | `bw5.run.classpathMode` | `libDir` | What to add to the engine's Java classpath: `libDir`, `dependencies`, `none` |
| `classpathPosition` | `bw5.run.classpathPosition` | `prepend` | Where those entries go: `prepend` or `append` |
| `projectUserHome` | `bw5.run.projectUserHome` | `false` | Set `user.home` to `target/` on the engine JVM |
| `includeTestScope` | `bw5.run.includeTestScope` | `false` | Give the engine the test-scoped projlibs and JARs too (aliases + classpath) |
| `disabledProcessStarters` | `bw5.run.disabledProcessStarters` | — | Glob patterns of process starters / service agents not to start (path or starter name) |
| `disabledStarterTypes` | `bw5.run.disabledStarterTypes` | — | Glob patterns of starter types not to start (e.g. `TimerEventSource`) |

**Generated files** (rewritten on every run, never commit them):

- `target/bwengine.properties` — `tibco.alias.*` entries for every projlib and JAR dependency, plus whatever `propertiesFile` adds. Passed to the engine with `-p`. Because `bw5:run` points the engine at the **project source directory** rather than a built EAR, `RepoLoader` reads the project's own `.designtimelibs` and then asks this file for `tibco.alias.<name>` for each File Alias name declared there. The plugin cannot guess that name — `bw5:designer-setup` records a Maven coordinate (`com.example:MyLib:1.0.0:projlib`), an entry added by hand in Designer is a file path — so it **reads the names out of `.designtimelibs`** and defines an alias for each one that maps to a resolved dependency. A filename alias (`tibco.alias.MyLib.projlib`, `tibco.alias.util-1.0.0.jar`) is also written as a baseline for projects that have no `.designtimelibs`. Guessing a single form instead is what produced `BWENGINE-100088 "Library alias undefined"`, in both directions.
- `target/.TIBCO/bwengine.tra` — a copy of the `bwengine.tra` next to the engine binary, passed with `--propFile`. The copy exists so the project can adjust launcher settings without writing to the TIBCO installation, which is usually shared and often read-only.

**Engine classpath.** The `tibco.alias.*` entries only resolve projlib and resource references; the Java classes behind Java activities and custom functions must be on the real JVM classpath, which the TRA launcher builds from `tibco.env.CUSTOM_EXT_PREPEND_CP` and `tibco.env.CUSTOM_EXT_APPEND_CP`. `classpathMode` decides what gets added to the generated TRA copy:

| Mode | Effect |
|------|--------|
| `libDir` *(default)* | Adds `target/bw-lib`, where `bw5:initialize` stages the resolved dependencies. The launcher expands a directory into the JARs it contains, so one entry covers all of them. Needs the staging step — use `mvn package bw5:run`; without it nothing is added and the build warns |
| `dependencies` | Adds each resolved JAR individually from the local Maven repository. Works without staging |
| `none` | Nothing is added; the engine runs with the installation classpath |

The default is `libDir` because a project whose Java activities or custom functions come from Maven dependencies cannot start without them — the engine throws `ClassNotFoundException` as soon as a process reaches one. Declaring the dependency is the developer saying the engine needs it. Use `none` to get the old behaviour back.

`classpathPosition=prepend` (the default) gives the project's own versions precedence. It also puts them ahead of the TIBCO hotfix, bouncycastle and Rendezvous entries that ship in `CUSTOM_EXT_PREPEND_CP`, so a transitive `xerces`, `log4j` or `commons-*` can shadow a library the engine itself depends on. Switch to `append` if the engine starts behaving oddly once dependencies are on the classpath.

This is the runtime counterpart of the design-time classpath that [`bw5:designer-setup`](#bw5designer-setup) injects into `designer.tra`.

**Test-scoped dependencies.** A BW testing framework or a mock is best declared with `<scope>test</scope>`, so it never reaches the EAR. `bw5:run` and `bw5:designer-setup` resolve the test scope but leave those artifacts out unless asked: with `-Dbw5.run.includeTestScope=true` they get `tibco.alias.*` entries and join the engine classpath — in `libDir` mode from their own `target/bw-test-lib` (added after `target/bw-lib`, which stays free of test dependencies because the EAR is built from it), in `dependencies` mode straight from the local repository. `-Dbw5.designerSetup.includeTestScope=true` stages them for Designer and records them in `.designtimelibs`. Because that file keeps the entry, `bw5:run` always aliases a test-scoped projlib listed there, flag or not — otherwise the engine would stop with `BWENGINE-100088 "Library alias undefined"`. Packaging goals do not resolve the test scope at all.

**Keeping starters quiet.** Locally, or under test, timers and pollers would hit real systems. List them in `disabledProcessStarters` (glob patterns on the repository path — with or without the leading slash and extension — or the starter name) or `disabledStarterTypes` (the starter `<pd:type>` or a service agent's `<resourceType>`, full or simple name), e.g. `-Dbw5.run.disabledStarterTypes=TimerEventSource,*JMS*EventSource`. The project sources and every projlib the engine can load are scanned; each match becomes `EnableOnStartup.<path>=false` in `bwengine.properties` — the same property TIBCO's deployment writes for a `<bwprocess>` whose `<enabled>` is `false` — and a pattern that matches nothing is reported. The engine applies it at startup only: the starter creates no jobs, but its shared resources are still initialised (a failing connection still fails), and an engine resume re-enables it.

```xml
<disabledProcessStarters>
    <processStarter>Billing/Retry*</processStarter>
</disabledProcessStarters>
<disabledStarterTypes>
    <starterType>TimerEventSource</starterType>
</disabledStarterTypes>
```

**Self-contained runs.** With `bw5.run.projectUserHome=true` the generated TRA also sets `user.home` to `target/`, so anything the engine or a Java activity resolves against `~` — `~/.TIBCO`, caches, temp files, whatever a JDBC driver or logging framework writes — stays inside the build directory and disappears with `mvn clean`. Off by default, because it also hides configuration the developer keeps in their real home directory. The process working directory is separate and controlled by `bw5.run.workingDir`.

**Extending `bw5:run`.** A goal in another plugin — a test runner that starts the engine, calls it and stops it — can extend `RunBwMojo` and reuse its whole setup (aliases, TRA copy, classpath, disabled starters) through a small, stable API instead of its internals:

| Member | Purpose |
|--------|---------|
| `additionalEngineProperties()` | Override to add `bwengine.properties` entries. They win over `propertiesFile`; disabled starters still come last |
| `additionalClasspathEntries()` | Override to add engine classpath entries — in front of the `classpathMode` ones with `prepend`, behind them with `append` |
| `prepareEngineLaunch()` | Generates the files and the command line (`EngineLaunch`) without starting anything |
| `startEngineProcess(EngineLaunch)` | Starts it, waits for the startup marker (`startupWaitSeconds`) and keeps its output going to the Maven log |
| `stopEngineProcess(Process)` | Terminates it, killing it if it is still running 30 s later |

```java
Process engine = startEngineProcess(prepareEngineLaunch());
try {
    // call the engine
} finally {
    stopEngineProcess(engine);
}
```

For full control, start `EngineLaunch.getCommand()` in `getWorkingDir()` yourself. The inherited parameters apply as usual; everything else in the class is internal.

---

### bw5:site

Generates HTML documentation from BW process definitions. Integrates with `mvn site`.

```bash
mvn site           # Full Maven site (includes process docs, test results, PMD, SpotBugs)
mvn bw5:site       # Process docs only, standalone
```

**Output** (`target/site/bw5/`):
- **Index page** — project overview, process list, dependency table
- **Per-process pages** — SVG diagram, activity table, transition table, data mapping table

---

## Dependency Management

Declare projlib dependencies like any Maven artifact using `<type>projlib</type>`:

```xml
<dependencies>
    <!-- BW5 library dependency -->
    <dependency>
        <groupId>com.example</groupId>
        <artifactId>common-framework</artifactId>
        <version>2.1.0</version>
        <type>projlib</type>
    </dependency>

    <!-- JAR dependency (usable in Java Code activities) -->
    <dependency>
        <groupId>org.apache.commons</groupId>
        <artifactId>commons-lang3</artifactId>
        <version>3.12.0</version>
    </dependency>
</dependencies>
```

Both projlibs and JARs are registered as `FileAliases` in `TIBCO.xml` — they are **never bundled** inside the EAR (matching standard BW5 deployment behaviour).

**Publish a projlib:**

```bash
# Publish to local repo
mvn install

# Publish to remote repo (Nexus/Artifactory)
mvn deploy
```

---

## Property Override Model

The plugin implements a **two-level property override model** for environment-specific configuration. This applies to both `bw5:bwear` (during `mvn package`) and `bw5:deploy-config` (standalone).

### Merge priority (lowest → highest)

1. `.substvar` default values
2. Global properties file (`bw5.deployConfig.globalPropertiesFile`)
3. Maven properties prefixed `bw5.global.*`
4. Project properties file (`bw5.deployConfig.projectPropertiesFile`)
5. Maven properties prefixed `bw5.project.*`

This model covers **global variables** (the `-deploy.xml` / `-deploy.properties` / `-values.yaml` / `-values-standalone.yaml`).
The **service** configuration (`-services.properties`, i.e. bindings/processes) has the **same**
two-level model, applied on top of the generated defaults:

1. Generated service defaults (single-binding template)
2. Common/global service properties file (`bw5.deployConfig.globalServicePropertiesFile`)
3. Project service properties file (`bw5.deployConfig.servicePropertiesFile`)
4. Maven properties prefixed `bw5.service.*`

Service override keys are the flat `bw[<par>]/...` keys found in `-services.properties` (e.g.
`bw[MyApp-LB.par]/bindings/binding[]/setting/java/maxHeapSize=512`); unlike variable overrides they
may also add new keys (extra bindings/machines).

### Choosing which level wins

By default the **project** level wins over the **global/common** level (a project file value
overrides the same key in the common file). This applies to both global variables and service
properties. Set `bw5.deployConfig.projectPropertiesPrecedence=false` to flip it so the common file
wins. Inline Maven properties (`bw5.project.*`, `bw5.global.*`, `bw5.service.*`) keep their usual
precedence regardless of this switch.

### Configuration

```xml
<!-- pom.xml — two-level override files (variables + services) -->
<plugin>
    <groupId>com.tibco.bw</groupId>
    <artifactId>bw5-maven-plugin</artifactId>
    <configuration>
        <globalPropertiesFile>${project.basedir}/../config/global.properties</globalPropertiesFile>
        <projectPropertiesFile>${project.basedir}/config/project.properties</projectPropertiesFile>
        <globalServicePropertiesFile>${project.basedir}/../config/common-services.properties</globalServicePropertiesFile>
        <servicePropertiesFile>${project.basedir}/config/service.properties</servicePropertiesFile>
        <!-- optional; default is true (project file wins over the common file) -->
        <projectPropertiesPrecedence>true</projectPropertiesPrecedence>
    </configuration>
</plugin>
```

### Properties file format

Standard Java `.properties` format. Keys must match variable names in `.substvar` files:

```properties
# config/prod.properties
JmsProviderUrl=tcp://mq.prod.example.com:7222
JmsProviderUrl_backup=tcp://mq2.prod.example.com:7222
DbConnectionString=jdbc:oracle:thin:@prod-db:1521/MYDB
```

### CI/CD pipeline example

```yaml
# .github/workflows/build.yml
- name: Build EAR for production
  run: |
    mvn package \
      -Dbw5.deployConfig.globalPropertiesFile=${{ runner.temp }}/global-prod.properties \
      -Dbw5.project.AppVersion=${{ github.ref_name }}
```

### Write merged values back to .substvar

```bash
# Patch source .substvar files with environment values (for Docker image bake)
mvn bw5:deploy-config \
    -Dbw5.deployConfig.updateSubstVarFiles=true \
    -Dbw5.deployConfig.projectPropertiesFile=config/prod.properties
```

---

## Archive Descriptor Support

The plugin automatically scans the BW project root for a `*.archive` file at the start of each build. You can also specify it explicitly:

```xml
<configuration>
    <archiveDescriptorFile>${basedir}/MyApp.archive</archiveDescriptorFile>
</configuration>
```

When a descriptor is found (auto-detected or explicit):
- Only processes reachable from `processStart` entry points (BFS) are included in the PAR
- Application name is read from the descriptor and used in `TIBCO.xml` and `manifest-bw5.json`
- PAR name is read from `processArchive/@name`
- SAR name is read from `sharedArchive/@name`

Both TIBCO Designer archive formats are supported: the Repository namespace format (`<enterpriseArchive>`) and the Archive Builder format (`xmlns:aa="http://xmlns.tibco.com/bw/archivedefn"`).

Without a descriptor, all `.process` files in the project are included and names default to `bw5.archiveName` (which defaults to `${project.artifactId}`).

---

## LibBuilder Descriptor Support

For projlib projects, the plugin auto-detects the TIBCO Designer `.libbuilder` file under the `Library/` subdirectory. When found, the resources listed in its `<resources>` element are included, plus what `buildlibrary` adds on its own:

- every project resource they reference, transitively — called subprocesses, XSD/WSDL schemas (absolute, relative and namespace-only imports), shared resources and their own references;
- every `.javaxpath` custom function, since mappings call those by prefix rather than by path.

Listing only a library's entry process is therefore enough: a project importing the library finds the subprocesses that process calls. Resources of *other* libraries the listed ones use are not copied in (`buildlibrary` embeds them); the importing project imports those libraries too and resolves them through its own aliases.

```
my-lib/
├── pom.xml
├── Library/
│   └── MyLibrary.libbuilder   ← auto-detected
├── SharedResources/
└── Services/
```

To specify the file explicitly:

```xml
<configuration>
    <libBuilderFile>${basedir}/Library/MyLibrary.libbuilder</libBuilderFile>
</configuration>
```

Without a `.libbuilder`, all BW project files are included (except system exclusions: `AESchemas/`, `vcrepo.dat`, `.designtimelibs`).

---

## Static Analysis & Vulnerability Scanning

The plugin's own build uses PMD and SpotBugs. You can integrate the same checks into your BW5 application projects.

### Run static analysis on the plugin

```bash
mvn verify          # compiles + tests + PMD + SpotBugs
mvn site            # generates HTML reports for all checks
```

### OWASP Dependency Check (vulnerability scanning)

Disabled by default to keep local builds fast. Enable on demand:

```bash
# Scan dependencies for known CVEs (downloads NVD database ~first run)
mvn verify -Dodc.skip=false

# With NVD API key for faster downloads (free at nvd.nist.gov)
mvn verify -Dodc.skip=false -Dnvd.api.key=<your-key>
```

Reports are written to `target/dependency-check-report.html` and `.json`. The build fails if any dependency has a CVSS score ≥ 7 (High severity).

### Integrate in CI

```yaml
# Run vulnerability scan in CI (not on every local build)
- name: Security scan
  run: mvn verify -Dodc.skip=false -Dnvd.api.key=${{ secrets.NVD_API_KEY }}
```

---

## Configuration Reference

### Full pom.xml example

```xml
<plugin>
    <groupId>com.tibco.bw</groupId>
    <artifactId>bw5-maven-plugin</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <extensions>true</extensions>
    <configuration>
        <!-- BW project location (default: ${basedir}) -->
        <bwProjectPath>${basedir}</bwProjectPath>

        <!-- PAR name inside the EAR -->
        <archiveName>${project.artifactId}</archiveName>

        <!-- SAR name inside the EAR -->
        <sharedArchiveName>Shared Archive</sharedArchiveName>

        <!-- Optional: TIBCO .archive descriptor for selective process inclusion -->
        <!-- <archiveDescriptorFile>${basedir}/MyApp.archive</archiveDescriptorFile> -->

        <!-- Optional: TIBCO .libbuilder descriptor (projlib only, auto-detected) -->
        <!-- <libBuilderFile>${basedir}/Library/MyLib.libbuilder</libBuilderFile> -->

        <!-- Deploy config generation (all true by default) -->
        <generateDeployXml>true</generateDeployXml>
        <generateProperties>true</generateProperties>
        <generateServicesProperties>true</generateServicesProperties>
        <generateValuesYaml>true</generateValuesYaml>
        <generateStandaloneValuesYaml>true</generateStandaloneValuesYaml>

        <!-- Property override files (optional) -->
        <!-- <globalPropertiesFile>${project.basedir}/../config/global.properties</globalPropertiesFile> -->
        <!-- <projectPropertiesFile>${project.basedir}/config/project.properties</projectPropertiesFile> -->
        <!-- <globalServicePropertiesFile>${project.basedir}/../config/common-services.properties</globalServicePropertiesFile> -->
        <!-- <servicePropertiesFile>${project.basedir}/config/service.properties</servicePropertiesFile> -->
        <!-- <projectPropertiesPrecedence>true</projectPropertiesPrecedence> -->

        <!-- Application <description>/<contact> in -deploy.xml (optional) -->
        <!-- <deployDescription>develop:1.0.1-SNAPSHOT</deployDescription> -->
        <!-- <deployContact>Team Name, team@example.com</deployContact> -->

        <!-- Skip all goals -->
        <skip>false</skip>
    </configuration>
</plugin>
```

### Common command-line flags

| Flag | Description |
|------|-------------|
| `-Dbw5.skip=true` | Skip all plugin goals |
| `-Dbw5.earOnly=true` | Assemble EAR only, no deploy configs |
| `-Dbw5.generateValuesYaml=false` | Skip `-values.yaml` generation |
| `-Dbw5.generateStandaloneValuesYaml=false` | Skip `-values-standalone.yaml` generation |
| `-Dbw5.generateServicesProperties=false` | Skip `-services.properties` generation |
| `-Dbw5.deployConfig.globalPropertiesFile=<path>` | Global property overrides |
| `-Dbw5.deployConfig.projectPropertiesFile=<path>` | Project property overrides |
| `-Dbw5.deployConfig.globalServicePropertiesFile=<path>` | Common/shared service (bindings/processes) overrides |
| `-Dbw5.deployConfig.servicePropertiesFile=<path>` | Project service (bindings/processes) overrides |
| `-Dbw5.deployConfig.projectPropertiesPrecedence=<bool>` | `true` (default) project file wins; `false` common file wins |
| `-Dbw5.deploy.description=<text>` | Application `<description>` in `-deploy.xml` (or legacy `-Ddeploy.description`) |
| `-Dbw5.deploy.contact=<text>` | Application `<contact>` in `-deploy.xml` (or legacy `-Ddeploy.contact`) |
| `-Dproject.package.directory=<dir>` | Write the EAR and deployment files to `<dir>` instead of `target/` (fastconnect property) |
| `-Ddeploy.descriptor.final=<file>` | Write the `-deploy.xml` to `<file>` (fastconnect property, e.g. `…-qa-final.xml`) |
| `-Dbw5.global.<name>=<value>` | Override individual global variable |
| `-Dbw5.project.<name>=<value>` | Override individual project variable |
| `-Dbw5.service.<key>=<value>` | Override individual service property (`bw[<par>]/...`) |
| `-Dbw5.archiveName=<name>` | Override PAR name |
| `-Dbw5.bwProjectPath=<path>` | Override BW project path |
| `-Dodc.skip=false` | Enable OWASP vulnerability scan |
