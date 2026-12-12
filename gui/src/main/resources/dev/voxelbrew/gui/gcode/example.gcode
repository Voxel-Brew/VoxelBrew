; VoxelBrew G-code highlighting sample
;LAYER:42
;TYPE:External perimeter
M17
G28 X Y ; Home X and Y
G90
M83
G92 E0
M104 S210
M109 T1 S220
M106 S128
M204 P1200
T2
G0 X20 Y20 Z0.2
G1 X100.25 Y-50.5 Z0.2 E1.234 F1800 ; Outer perimeter
g1x100y50e.125f1800
G2 X20 Y20 I10 J0
G1 X10 (inline comment with G90) Y+20.5
N123 G1 X100 Y50*42
G38.2 Z-10 F100
G4 P500
M400
M117 Printing started (display message)
SET_PRESSURE_ADVANCE ADVANCE=0.04
M12345 ; Unknown command
M107
M84
