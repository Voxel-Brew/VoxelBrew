# Choosing a machine preset

Select the printer and nozzle, then choose the installation in **Process**.
The printer entry describes the build volume and hardware. The slicer also needs
the machine's startup, shutdown and tool settings. Re-slice saved jobs after
changing presets. Existing G-code keeps its original commands.

## Tested combinations

These combinations have slicing tests with a 0.4 mm nozzle. The tests inspect
files and do not operate physical printers.

| Slicer            | Printer models                                                                                                |
| ----------------- | ------------------------------------------------------------------------------------------------------------- |
| PrusaSlicer 2.7.2 | Prusa MINI and MINI+, MK2S, MK2.5 and MK2.5S, MK3, MK3S and MK3S+, MK3.5, MK3.9, MK4, XL with 1, 2 or 5 tools |
| PrusaSlicer 2.7.2 | Snapmaker J1 and J1s, A250, A250T, F250, A350, A350T and F350                                                 |
| OrcaSlicer 2.5.0  | Prusa CORE One, CORE One L, MK4S and Snapmaker Artisan                                                        |
| OrcaSlicer 2.5.0  | Bambu Lab A1, A1 mini, A2L, H2C, H2D, H2D Pro, H2S, P1P, P1S, P2S, X1, X1 Carbon, X1E and X2D                 |

PrusaSlicer reads PrusaResearch.ini and Snapmaker.ini from the selected
installation. Keep the installation's resources alongside its executable.
J1s uses the J1 preset. The single-tool A250T and F250 use A250, and A350T
and F350 use A350. These presets assume the standard carriage and build plate.
If a saved MK3, MK3S, MK3S+, MK3.5 or MK3.5S shows 220 mm of height,
reselect its updated 210 mm profile before slicing.

Managed OrcaSlicer uses vendor presets packaged with VoxelBrew. Bambu jobs
retain the original G-code 3MF package. Other printers receive the G-code
from the first plate. A matching material preset must exist for the machine.

## Additional models

If a matching preset is unavailable, the build volume can still be used for layout.
The pinned slicers have no automatic match in VoxelBrew for Bambu H3C,
Prusa CORE One+ and L+ variants (including Gen2 and INDX), i3 3mm, i3 MK1,
MK2, MK3.5S, MK3.9S, Pro HT90, XL+ variants, Snapmaker Original, A150
or Artisan Premium. A similarly named machine can have a different tool changer
or probing procedure.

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
