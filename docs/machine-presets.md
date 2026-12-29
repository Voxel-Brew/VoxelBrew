# Choosing a machine preset

Select the printer and nozzle, then choose the installation in **Process**.
The printer entry describes the build volume and hardware. The slicer also needs
the machine's startup, shutdown and tool settings. Re-slice saved jobs after
changing presets. Existing G-code keeps its original commands.

## Tested combinations

These combinations have slicing tests with a 0.4 mm nozzle. The tests inspect
files and do not operate physical printers.

| Slicer                   | Printer models                                                                                                                             |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------ |
| PrusaSlicer 2.9.8        | Prusa i3 3mm, i3 MK1, MK2, MINI and MINI+, MK2S, MK2.5 and MK2.5S, MK3, MK3S and MK3S+, MK3.5, MK3.5S, MK3.9, MK4, XL with 1, 2 or 5 tools |
| PrusaSlicer 2.9.8        | Snapmaker Original, A150, J1 and J1s, A250, A250T, F250, A350, A350T and F350                                                              |
| PrusaSlicer 2.9.8        | Prusa MK3.9S, XL+ with 1, 2 or 5 tools, CORE One+ Gen2 INDX and CORE One L+ INDX with 4 or 8 tools, Pro HT90                               |
| Bambu Studio 02.09.02.65 | Bambu Lab H3C                                                                                                                              |
| OrcaSlicer 2.5.5         | Prusa CORE One, CORE One+, CORE One+ Gen2, CORE One L, CORE One L+, MK4S, Snapmaker Artisan, Artisan Premium and U1                        |
| OrcaSlicer 2.5.5         | Bambu Lab A1, A1 mini, A2L, H2C, H2D, H2D Pro, H2S, P1P, P1S, P2S, X1, X1 Carbon, X1E and X2D                                              |

PrusaSlicer reads PrusaResearch.ini and Snapmaker.ini from the selected
installation. Keep the installation's resources alongside its executable.
J1s uses the J1 preset. The single-tool A250T and F250 use A250, and A350T
and F350 use A350. These presets assume the standard carriage and build plate.
The 2.9.8 Snapmaker presets reserve 5 mm of build height. Reselect A250, A250T and F250 for 230 mm or A350, A350T and F350 for 325 mm in older documents.
If a saved MK3, MK3S, MK3S+, MK3.5 or MK3.5S shows 220 mm of height,
reselect its updated 210 mm profile before slicing.

On Windows and Linux, install OrcaSlicer 2.5.5 in **Slicers > Configure slicers** to update a managed installation. Existing custom OrcaSlicer 2.5.0 configurations still accept their own JSON files. Managed OrcaSlicer uses vendor presets packaged with VoxelBrew. Bambu jobs
retain the original G-code 3MF package. Other printers receive the G-code
from the first plate. A matching material preset must exist for the machine.

## Installation and hardware details

- VoxelBrew includes the additional Prusa Research machine settings. INDX profiles assume 0.4 mm high-flow nozzles. HT90 uses material-specific chamber and filament commands.
- Reselect the Pro HT90 or i3 3mm printer in older documents. HT90 uses a centered circular bed. The i3 3mm profile uses Y from 3 to 203 mm and the 2.9 mm extrusion diameter from the [archived PLA preset](https://github.com/prusa3d/PrusaSlicer-settings/blob/3064a6c872fa3fb32cf120b5a6e0807dbef1487b/old/Slic3r%20settings%203mm/filament/Prusa%20PLA%202.85mm.ini). Check your stock against this setting.
- Original and A150 use the Snapmaker Luban startup and shutdown sequence for a stock single extruder and heated bed. MK3.5S shares the MK3.5 preset. Single-tool CORE One+ models share the corresponding CORE One or L preset. Artisan Premium uses the Artisan dual extrusion module preset.
- For H3C, select **Bambu Studio (H3C)** and point it to the installed Windows executable. Keep its resources/profiles/BBL directory in place. VoxelBrew reads the machine, process and material presets from that installation. The tested setup uses one PLA filament and a 0.4 mm nozzle. The H3C profile describes nine interchangeable nozzles on one extruder.

## Custom presets

Use **Slicers > Configure slicers** to supply a compatible machine configuration.
Check the printer's firmware, tool count, nozzle diameters and build volume before
using a custom preset.

- **PrusaSlicer** accepts a flat exported INI for a non-Bambu machine. Set
  `printer_settings_id` to the exact VoxelBrew printer ID. Include `printer_model`,
  `gcode_flavor`, `nozzle_diameter`, `start_gcode` and `end_gcode`. Use one
  comma-separated nozzle diameter per tool. VoxelBrew supplies the document's
  temperatures and print settings.
- **OrcaSlicer** accepts complete machine, filament and process JSON files.
  The machine must match the model and nozzle configuration and include
  `machine_start_gcode` and `machine_end_gcode`.
- **CuraEngine** requires a matching definition and a settings properties file
  containing `voxelbrew.printer_id` for vendor machines. Provide
  `machine_start_gcode`, `machine_end_gcode` and `machine_gcode_flavor` through
  the definition or settings file.

Use the Generic Marlin preset only for hardware configured for generic Marlin G-code.
