# Build surfaces and bed temperature

In **Slicer → Process**, select the installed **Build surface**. The **Bed temperature (°C)** field shows the project-wide target. Enter a whole number and press Enter to save a manual override. **Reset to preset** follows the current surface, printer profile and filament again.

The target applies to the first and later layers on every virtual plate. If filament assignments produce different presets, or a combination has no preset, enter a manual value before slicing. Editing the settings clears the saved slices. Printer-specific limits apply where listed below.

![Slicer build surface and a manual bed temperature](screenshots/slicer-bed-temperature.png)

## Preset temperatures in °C

| Surface      | PLA                                              | PETG                                             |
| ------------ | ------------------------------------------------ | ------------------------------------------------ |
| Generic      | 60                                               | 80                                               |
| Smooth PEI   | 60                                               | 70 for Bambu Lab profiles                        |
| Textured PEI | 65 for Bambu Lab profiles, 60 for other profiles | 70 for Bambu Lab profiles, 85 for other profiles |
| SuperTack    | 45 for Bambu Lab profiles                        | Manual value required                            |

Smooth PEI with PETG on other profiles and SuperTack with PLA on other profiles require a manual value. Generic preserves the defaults used by older projects. PEI presets use the manufacturers' guidance as starting points. The SuperTack and textured PEI PLA values for Bambu Lab profiles come from Bambu Lab's A1 comparison. The table uses one target for the entire print. [Prusa PLA guide](https://help.prusa3d.com/article/pla_2062), [Prusa PETG guide](https://help.prusa3d.com/article/petg_2059), [Bambu Lab filament guide](https://cdn1.bambulab.com/filament/filament-guide/250123/filament-guide-en.pdf), [Bambu Lab SuperTack comparison](https://bambu-lab-uk.myshopify.com/products/bambu-cool-plate-supertack).

The supported range starts at 0 °C. The A1 mini is capped at 80 °C, the A1 and P1S at 100 °C. Other profiles use an application ceiling of 150 °C. Check the actual printer and surface guidance before selecting a manual target. [A1 mini specifications](https://cdn1.bambulab.com/documentation/quick-start-f507128172bdf/Quick%20start%20guide%20-%20A1%20mini-EN.pdf#page=14), [A1 specifications](https://cdn1.bambulab.com/documentation/quick-start-a75adcb1d5d5e/Quick%20Start%20Guide%20for%20A1.pdf#page=22), [P1S specifications](https://cdn1.bambulab.com/documentation/quick-start-59b0cefdc0fc4/P1S/English%20version-Quick%20Start%20Guide%20for%20P1S.pdf#page=13).

## CLI

```shell
voxelbrew --document model.vxb slicer process set --build-surface textured-pei --bed-temperature 65
voxelbrew --document model.vxb slicer process set --bed-temperature preset
voxelbrew --document model.vxb slicer process set --show-bed-temperature
```
