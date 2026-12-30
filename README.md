# VoxelBrew CAD

[![Build on master](https://github.com/Voxel-Brew/VoxelBrew/actions/workflows/check.yml/badge.svg?branch=master)](https://github.com/Voxel-Brew/VoxelBrew/actions/workflows/check.yml?query=branch%3Amaster)
[![License: AGPL v3](https://img.shields.io/badge/license-AGPL--3.0-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Voxel-Brew/VoxelBrew)](https://github.com/Voxel-Brew/VoxelBrew/releases/latest)

[![Download VoxelBrew 1.0.0 for Windows x64 (installer)](https://img.shields.io/badge/%F0%9F%AA%9F_Windows_x64-1.0.0-0078D4?style=for-the-badge)](https://github.com/Voxel-Brew/VoxelBrew/releases/download/v1.0.0/VoxelBrew-1.0.0-windows-x64-Setup.exe)
[![Download VoxelBrew CLI 1.0.0 for Intel macOS (ZIP)](https://img.shields.io/badge/macOS_Intel_CLI-1.0.0-222222?style=for-the-badge&logo=apple&logoColor=white)](https://github.com/Voxel-Brew/VoxelBrew/releases/download/v1.0.0/VoxelBrewCLI-1.0.0-macos-x64.zip)
[![Download VoxelBrew 1.0.0 for Linux x64 (desktop ZIP)](https://img.shields.io/badge/Linux_x64-1.0.0-FCC624?style=for-the-badge&logo=linux&logoColor=black)](https://github.com/Voxel-Brew/VoxelBrew/releases/download/v1.0.0/VoxelBrew-1.0.0-linux-x64.zip)

## About

VoxelBrew is an open-source parametric CAD application for 3D designers and makers.
Design parts, refine their dimensions, and prepare them for 3D printing in one
workspace. With a focus on ease of use and flexibility, VoxelBrew aims to make
modeling approachable for beginners while giving experienced designers room to
experiment and extend their workflow.

Create editable models in the desktop application, export them for printing, or
use an integrated slicer provider to turn your designs into printer-ready jobs.
A headless command-line interface also supports modeling and automation.

VoxelBrew supports **Windows, macOS, and Linux**.

[Download the latest release](https://github.com/Voxel-Brew/VoxelBrew/releases/latest).

### Install the desktop application and CLI

Each desktop installer includes the `VoxelBrewCLI` launcher and a bundled Java runtime.

| Platform         | Install                                                                          | Try the CLI                                                                                                             |
| ---------------- | -------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------- |
| Windows          | Run the `-Setup.exe` installer.                                                  | In PowerShell, run `& "$env:LOCALAPPDATA\Programs\VoxelBrew\VoxelBrewCLI.exe" --help` for the default install location. |
| Debian or Ubuntu | From the download directory, run `sudo apt install ./VoxelBrew-*-linux-x64.deb`. | Run `VoxelBrewCLI --help`.                                                                                              |
| macOS            | Open the DMG and drag VoxelBrew to Applications.                                 | Run `/Applications/VoxelBrew.app/Contents/MacOS/VoxelBrewCLI --help`.                                                   |

The Windows installer, Debian/Ubuntu package, and macOS app register VoxelBrew as an editor for `.vxb` designs. Double-click a design in your file manager or choose VoxelBrew from **Open with** if another app is your default.

On other Linux distributions, extract the desktop ZIP and run `./VoxelBrew/bin/VoxelBrewCLI --help`.
For a CLI-only installation, extract the separate `VoxelBrewCLI` ZIP for your platform.

### Choose which updates to receive

Open **Settings → Updates** to receive patches only, minor and patch updates (the default),
or all updates, including major upgrades. A manual check in the updater lets you choose any
available release category for that download.

The CLI uses the same saved preference. Pass one of `--patch`, `--minor`, or `--major` to
set the largest version change allowed for a single run, or use `--version` for an exact release.

```sh
VoxelBrewCLI settings update check --major
VoxelBrewCLI settings update --patch
VoxelBrewCLI settings update --version 1.0.11
VoxelBrewCLI settings set --key update.level --value minor
```

### Connect an MCP client

In **Settings → MCP Server**, choose **Apply and start**, then select **Codex**,
**Claude Code**, **VS Code**, or **Cursor** under **Set up MCP client**. This adds or
refreshes the `voxelbrew` entry in that client's user configuration. Close the
client before writing its settings, then restart or reload it to connect. For
custom VS Code profiles, missing clients, or settings VoxelBrew cannot safely
edit, use **Copy client configuration** and merge the snippet into the target
profile instead of replacing the whole file.

Keep the resulting configuration and clipboard text private: they contain the
loopback server's access token. Disable MCP server synchronization in VS Code
Settings Sync before saving or pasting the VS Code configuration; that setting
can copy the token to other devices. Keep VoxelBrew running while the client is in use.
Choose a fixed port if you want to keep the same endpoint across restarts. If the
endpoint changes or you regenerate the token, run setup again for each client.

### Features

- **Parametric modeling:** create dimensioned sketches, extrude by distance or up to
  a plane or flat body face, including angled ones, and cut holes. Extrusions follow their
  reference planes and faces as you edit the model.
- **Editable history:** revisit earlier modeling steps, roll back the timeline,
  and undo or redo changes.
- **Save and reopen:** keep your editable designs in VoxelBrew's `.vxb` format.
  The desktop app also keeps a recovery copy in `~/.voxelbrew/backups` after
  five minutes of unsaved changes or ten editing operations, whichever comes
  first. When you reopen a project with a backup, you can load the backup or
  open the saved file. If you choose the saved file and it opens successfully,
  VoxelBrew deletes the offered backup. A project saved after its backup session
  closed opens directly. If the saved file cannot be read, VoxelBrew still
  offers recovery.
  Choosing recovery saves the recovered changes to the original project file.
  If opening that file failed, recovery leaves the changes open for Save As.
  For an untitled project, choose a destination in Save As.
  Saving the current changes removes the session backup immediately. Further
  edits can create a fresh backup.
  A crash or failed save leaves the backup available. Starting VoxelBrew without
  a project also offers recovery for an untitled design. Older backups created
  before session tracking can still be opened directly from the backups folder.
  Change either threshold
  or disable backups in **Settings → Project autosave**. Turning autosave off
  deletes the recovery copy for the current editing session only.
- **3D printing workflow:** export STL and 3MF files, configure slicing, and
  inspect toolpaths before printing.
- **Desktop and command line:** work visually in the JavaFX desktop application
  or automate operations through the headless CLI.
- **Extensible workflows:** add importers, exporters, slicer providers, and printer
  integrations through public APIs.

### Screenshots

The Designer, Slicer, and Printer workspaces in the light theme, captured from
the Windows desktop application.

**Designer** — build and edit parametric parts.

![Designer workspace in the light theme](docs/screenshots/designer-light.png)

Choose a sketch plane, then draw your profile with precise dimensions.

![Choosing a plane for a new sketch in the light theme](docs/screenshots/sketch-plane-light.png)

![Creating a rectangle and circle in the light-themed sketch editor](docs/screenshots/sketch-drawing-light.png)

**Slicer** — prepare a plate and preview its generated toolpaths.

Choose a build surface and adjust the bed target in [Slicer process settings](docs/bed-temperature.md).

On Windows and Linux, open **Slicers > Configure slicers**, choose PrusaSlicer
or OrcaSlicer, and click **Install**. The CLI offers the same downloads with
`slicer install prusa-slicer` and `slicer install orca`. Both frontends share
installed engines, which work offline. You can also configure an existing
executable. Select your installation in the **Process** tab. macOS includes
both engines. Choose a slicer with a matching [machine preset](docs/machine-presets.md)
before generating G-code. Install PrusaSlicer 2.9.8 through the same menu to update older managed versions. On Linux x86-64, VoxelBrew uses the checksum-pinned [pkgforge AppImage](https://github.com/pkgforge-dev/PrusaSlicer-AppImage). For H3C, configure Bambu Studio on Windows.

![Slicer workspace in the light theme](docs/screenshots/slicer-light.png)

**Printer** — select a sliced plate and export its G-code or send it to a
configured printer. This example uses a profile-only job with no device connected.

![Printer workspace in the light theme](docs/screenshots/printer-profile-only.png)

## Bug reports and contributions

Found a bug? [Open a GitHub issue](https://github.com/Voxel-Brew/VoxelBrew/issues/new?template=bug_report.md)
with the steps to reproduce it, what you expected to happen, and what happened
instead. Include your VoxelBrew version, operating system, and any relevant logs
or screenshots.

Contributions are welcome, from bug fixes and documentation improvements to new
features. Fork the repository and
[submit a pull request](https://github.com/Voxel-Brew/VoxelBrew/pulls).
Please read the [contributor instructions](AGENTS.md) before making changes.

## Development

You can fork VoxelBrew and build on it under the terms of the
[GNU Affero General Public License v3.0](LICENSE). The application uses Java 21,
JavaFX, and Gradle, with Open CASCADE providing the native CAD kernel.

You can also extend VoxelBrew through its public APIs, maintained in independent
repositories under the MIT license:

| API                                                  | Purpose                                            |
| ---------------------------------------------------- | -------------------------------------------------- |
| [Model](https://github.com/Voxel-Brew/api-model)     | Shared model values and validation helpers.        |
| [Import](https://github.com/Voxel-Brew/api-import)   | File import contracts and provider interfaces.     |
| [Export](https://github.com/Voxel-Brew/api-export)   | File export contracts and provider interfaces.     |
| [Slicer](https://github.com/Voxel-Brew/api-slicer)   | Slicer provider and plate operation contracts.     |
| [Printer](https://github.com/Voxel-Brew/api-printer) | Physical printer and device integration contracts. |

The slicer API now uses provider discovery and operation dialogs. Existing slicer plugins
must migrate their implementations and service registrations and recompile against the
matching API. See the [developer guide](docs/DEV_README.md#develop-a-slicer-plugin).

## License

VoxelBrew is licensed under the
[GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE).

The five public API repositories listed above are separately licensed under the
MIT license; each repository includes its own license file. This does not change
the application's AGPL license. See the
[third-party notices](THIRD_PARTY_NOTICES.md) for dependency licensing details.

## Configuring printers

Configure named physical printers with an embedded hardware profile and an installed driver. Driver Virtual UI forms collect and validate settings inline. Versioned JSON files in `~/.voxelbrew/printers` contain credentials with owner-only permissions. Documents contain only resolved hardware and target IDs. Custom profiles and copied pictures live in `~/.voxelbrew/profiles`; bundled definitions are read-only.

Choose a saved printer by name when slicing, or select a standalone profile for artifact export. Missing devices or drivers require explicit reconfiguration. Submission success means acceptance; uncertain submissions are never retried automatically.

In the CLI, list the printer's available filament sources, materials, and colors, then pass a source ID when submitting a single-filament job:

```sh
VoxelBrewCLI printer filaments --device "Lab printer"
VoxelBrewCLI printer print model.vxb --device "Lab printer" --filament ams-1-3
```

Omit `--filament` to keep the job's existing routing. Selecting a Happy Hare gate updates the printer's T0 mapping, which print-start macros can override.

See [driver and profile development](docs/DEV_README.md) for architecture, plugins, storage, and CLI examples.
