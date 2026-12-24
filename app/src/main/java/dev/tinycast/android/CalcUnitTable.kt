package dev.tinycast.android

/**
 * Every unit the calculator knows, as `symbol|name|size in base units|spellings|offset`, under the kind it measures.
 * Copied from Tinycast's CalcUnitCatalog (AGPL-3.0). The offset is only for temperatures.
 */
internal const val CALC_UNIT_TABLE = """
LENGTH
mm|Millimeters|0.001|mm,millimeter,millimeters,millimetre,millimetres
cm|Centimeters|0.01|cm,centimeter,centimeters,centimetre,centimetres
dm|Decimeters|0.1|dm,decimeter,decimeters,decimetre,decimetres
m|Meters|1.0|m,meter,meters,metre,metres
km|Kilometers|1000.0|km,kilometer,kilometers,kilometre,kilometres
in|Inches|0.0254|in,inch,inches
ft|Feet|0.3048|ft,foot,feet
yd|Yards|0.9144|yd,yard,yards
mi|Miles|1609.344|mi,mile,miles
nmi|Nautical miles|1852.0|nmi,nauticalmile,nauticalmiles,nautical mile,nautical miles
ly|Light years|9460730472580800.0|ly,lightyear,lightyears,light year,light years
pc|Parsecs|3.0856775814913673e16|pc,parsec,parsecs
au|Astronomical units|149597870700.0|au,astronomical unit,astronomical units
fathom|Fathoms|1.8288|fathom,fathoms
furlong|Furlongs|201.168|furlong,furlongs
Å|Ångströms|1e-10|å,angstrom,angstroms,ångström,ångströms
µm|Micrometers|1e-06|µm,μm,um,micron,microns,micrometer,micrometers,micrometre,micrometres
ch|Chains|20.1168|ch,chain,chains
rod|Rods|5.0292|rod,rods
league|Leagues|4828.032|league,leagues
ls|Light seconds|299792458.0|ls,light second,light seconds,lightsecond,lightseconds
PIXELS
px|Pixels|1.0|px,pixel,pixels
rem|REM|16.0|rem,rems
em|EM|16.0|em,ems
PIXEL_AREA
px²|Square pixels|1.0|px2
PIXEL_DENSITY
ppi|Pixels per inch|39.37007874015748|ppi,px/in,px/inch,px/inches,pixels/inch
px/cm|Pixels per centimeter|100.0|px/cm
px/mm|Pixels per millimeter|1000.0|px/mm
px/m|Pixels per meter|1.0|px/m
WEIGHT
mg|Milligrams|1e-06|mg,milligram,milligrams
g|Grams|0.001|g,gram,grams
kg|Kilograms|1.0|kg,kilogram,kilograms,kilo,kilos
oz|Ounces|0.028349523125|oz,ounce,ounces
lb|Pounds|0.45359237|lb,lbs,pound,pounds
t|Tonnes|1000.0|t,ton,tons,tonne,tonnes
ct|Carats|0.0002|ct,carat,carats
ozt|Troy ounces|0.0311034768|ozt,troy ounce,troy ounces,troy oz
st|Stone|6.35029318|st,stone
short ton|US tons|907.18474|shortton,uston
long ton|UK tons|1016.0469088|longton,ukton
gr|Grains|6.479891e-05|grain,grains
dwt|Pennyweights|0.00155517384|dwt,pennyweight,pennyweights
slug|Slugs|14.593902937206364|slug,slugs
Da|Daltons|1.6605390666e-27|Da,dalton,daltons,amu
cwt|Hundredweight|45.359237|cwt,hundredweight
TEMPERATURE
°C|Celsius|1.0|c,°c,ºc,celsius,centigrade|273.15
°F|Fahrenheit|0.5555555555555556|f,°f,ºf,fahrenheit|255.3722222222222
K|Kelvin|1.0|k,kelvin,kelvins
TIME
ms|Milliseconds|0.001|ms,millisecond,milliseconds
s|Seconds|1.0|s,sec,secs,second,seconds
min|Minutes|60.0|min,mins,minute,minutes
hr|Hours|3600.0|h,hr,hrs,hour,hours
day|Days|86400.0|d,day,days
week|Weeks|604800.0|wk,week,weeks
mo|Months|2629746.0|mo,month,months
yr|Years|31556952.0|yr,year,years
fortnight|Fortnights|1209600.0|fortnight,fortnights
decade|Decades|315569520.0|decade,decades
century|Centuries|3155695200.0|century,centuries
millennium|Millennia|31556952000.0|millennium,millennia,millenniums
workdays|Workdays|28800.0|workday,workdays,businessday,businessdays
AREA
mm²|Square millimeters|1e-06|mm2,sqmm,sq mm,square millimeter,square millimeters,square millimetre,square millimetres
cm²|Square centimeters|0.0001|cm2,sqcm,sq cm,square centimeter,square centimeters,square centimetre,square centimetres
dm²|Square decimeters|0.01|dm2,sqdm
m²|Square meters|1.0|m2,sqm,sq m,square meter,square meters,square metre,square metres
km²|Square kilometers|1000000.0|km2,sqkm,sq km,square kilometer,square kilometers,square kilometre,square kilometres
in²|Square inches|0.00064516|in2,sqin,sq in,square inch,square inches
ft²|Square feet|0.09290304|ft2,sqft,sq ft,square foot,square feet
yd²|Square yards|0.83612736|yd2,sqyd,sq yd,square yard,square yards
mi²|Square miles|2589988.110336|mi2,sqmi,sq mi,square mile,square miles
acre|Acres|4046.8564224|acre,acres
ha|Hectares|10000.0|ha,hectare,hectares
VOLUME
mL|Milliliters|1e-06|ml,milliliter,milliliters,millilitre,millilitres
µL|Microliters|1e-09|ul,µl,μl,microliter,microliters,microlitre,microlitres
cL|Centiliters|1e-05|cl,centiliter,centiliters,centilitre,centilitres
dL|Deciliters|0.0001|dl,deciliter,deciliters,decilitre,decilitres
L|Liters|0.001|l,liter,liters,litre,litres
kL|Kiloliters|1.0|kl,kiloliter,kiloliters,kilolitre,kilolitres
ML|Megaliters|1000.0|megaliter,megaliters,megalitre,megalitres
metric cup|Metric cups|0.00025|metric cup,metric cups
bu|Bushels|0.03523907016688|bu,bushel,bushels
bbl|Barrels|0.158987294928|bbl,barrel,barrels
acre ft|Acre-Feet|1233.48183754752|acre foot,acre feet
cup|Cups|0.0002365882365|cup,cups
tbsp|Tablespoons|1.478676478125e-05|tbsp,tablespoon,tablespoons
tsp|Teaspoons|4.92892159375e-06|tsp,teaspoon,teaspoons
gal|Gallons|0.003785411784|gal,gallon,gallons
qt|Quarts|0.000946352946|qt,quart,quarts
pt|Pints|0.000473176473|pt,pint,pints
fl oz|Fluid ounces|2.95735295625e-05|floz,fl oz
mm³|Cubic millimeters|1e-09|mm3
cm³|Cubic centimeters|1e-06|cm3,cc,cubic centimeter,cubic centimeters,cubic centimetre,cubic centimetres
dm³|Cubic decimeters|0.001|dm3
m³|Cubic meters|1.0|m3,cu m,cubic meter,cubic meters,cubic metre,cubic metres
in³|Cubic inches|1.6387064e-05|in3,cu in,cubic inch,cubic inches
ft³|Cubic feet|0.028316846592|ft3,cu ft,cubic foot,cubic feet
yd³|Cubic yards|0.764554857984|yd3,cu yd,cubic yard,cubic yards
km³|Cubic kilometers|1000000000.0|km3,cubic km,cubic kilometer,cubic kilometers,cubic kilometre,cubic kilometres
mi³|Cubic miles|4168181825.440579584|mi3,cubic mi,cubic mile,cubic miles
gill|Gills|0.00011829411825|gill,gills
cord|Cords|3.624556363776|cord,cords
shot|Shots|4.436029434375e-05|shot,shots,jigger,jiggers
VOLUME_FLOW
L/s|Liters per second|0.001|l/s,l/sec
L/min|Liters per minute|1.6666666666666667e-05|l/min,lpm
L/h|Liters per hour|2.7777777777777776e-07|l/h,l/hr,lph
m³/s|Cubic meters per second|1.0|m3/s,m3/sec
m³/h|Cubic meters per hour|0.0002777777777777778|m3/h,m3/hr
gal/min|Gallons per minute|6.30901964e-05|gal/min,gpm
FUEL_ECONOMY
km/L|Kilometers per liter|1000000.0|km/l
mpg|Miles per gallon|425143.707430272|mpg
FUEL_CONSUMPTION
L/100km|Liters per 100 kilometers|1e-08|l/100km
DIGITAL_STORAGE
bit|Bits|0.125|bit,bits
nibble|Nibbles|0.5|nibble,nibbles
B|Bytes|1.0|b,byte,bytes
kB|Kilobytes|1000.0|kb,kilobyte,kilobytes
MB|Megabytes|1000000.0|mb,megabyte,megabytes
GB|Gigabytes|1000000000.0|gb,gigabyte,gigabytes
TB|Terabytes|1000000000000.0|tb,terabyte,terabytes
PB|Petabytes|1000000000000000.0|pb,petabyte,petabytes
KiB|Kibibytes|1024.0|kib,kibibyte,kibibytes
MiB|Mebibytes|1048576.0|mib,mebibyte,mebibytes
GiB|Gibibytes|1073741824.0|gib,gibibyte,gibibytes
TiB|Tebibytes|1099511627776.0|tib,tebibyte,tebibytes
PiB|Pebibytes|1125899906842624.0|pib,pebibyte,pebibytes
EB|Exabytes|1e18|eb,exabyte,exabytes
EiB|Exbibytes|1152921504606846976.0|eib,exbibyte,exbibytes
ZB|Zettabytes|1e21|zb,zettabyte,zettabytes
YB|Yottabytes|1e24|yb,yottabyte,yottabytes
ANGLE
rad|Radians|1.0|rad,radian,radians
deg|Degrees|0.017453292519943295|deg,degree,degrees,°
grad|Gradians|0.015707963267948967|grad,grads,gradian,gradians,gon
arcmin|Arcminutes|0.0002908882086657216|arcmin,arcminute,arcminutes
arcsec|Arcseconds|4.84813681109536e-06|arcsec,arcsecond,arcseconds
turn|Turns|6.283185307179586|turn,turns,rev,revolution,revolutions
SPEED
m/s|Meters per second|1.0|mps,m/s,m/sec
km/h|Kilometers per hour|0.2777777777777778|kmh,kph,km/h,km/hr,kmph
mph|Miles per hour|0.44704|mph,mi/h,mi/hr
ft/s|Feet per second|0.3048|fps,ft/s,ft/sec
kn|Knots|0.5144444444444445|kn,knot,knots
km/s|Kilometers per second|1000.0|km/s,km/sec
mach|Mach|340.29|mach
in/s|Inches per second|0.0254|ips,in/s
ft/min|Feet per minute|0.00508|fpm,ft/min
PRESSURE
Pa|Pascals|1.0|pa,pascal,pascals
hPa|Hectopascals|100.0|hpa
kPa|Kilopascals|1000.0|kpa
bar|Bar|100000.0|bar,bars
mbar|Millibar|100.0|mbar,millibar,millibars
psi|PSI|6894.757293168|psi
atm|Atmospheres|101325.0|atm,atmosphere,atmospheres
mmHg|Millimeters of mercury|133.322387415|mmhg
Torr|Torr|133.32236842105263|torr
inHg|Inches of mercury|3386.389|inhg
DATA_RATE
bps|Bits per second|0.125|bps
Kbps|Kilobits per second|125.0|kbps,kbit/s,kb/s
Mbps|Megabits per second|125000.0|mbps,mbit/s,mb/s
Gbps|Gigabits per second|125000000.0|gbps,gbit/s,gb/s
Tbps|Terabits per second|125000000000.0|tbps,tbit/s,tb/s
Bps|Bytes per second|1.0|Bps
kBps|Kilobytes per second|1000.0|kBps,KBps
MBps|Megabytes per second|1000000.0|MBps
GBps|Gigabytes per second|1000000000.0|GBps
TBps|Terabytes per second|1000000000000.0|TBps
ACCELERATION
m/s²|Meters per second squared|1.0|m/s2,mps2
ft/s²|Feet per second squared|0.3048|ft/s2,fps2
gee|Standard gravity|9.80665|gee,gforce,g-force
FORCE
N|Newtons|1.0|n,newton,newtons
dyn|Dynes|1e-05|dyn,dyne,dynes
kgf|Kilograms force|9.80665|kgf,kp,kilogramforce
ENERGY
J|Joules|1.0|j,joule,joules
kJ|Kilojoules|1000.0|kj,kilojoule,kilojoules
Wh|Watt hours|3600.0|wh
mWh|Milliwatt hours|3.6|mwh
kWh|Kilowatt hours|3600000.0|kwh
MWh|Megawatt hours|3600000000.0|MWh,MWH,Mwh,megawatthour,megawatthours
GWh|Gigawatt hours|3600000000000.0|GWh,gwh,gigawatthour,gigawatthours
TWh|Terawatt hours|3600000000000000.0|TWh,twh,terawatthour,terawatthours
cal|Calories|4.184|cal,calorie,calories
kcal|Kilocalories|4184.0|kcal,kilocalorie,kilocalories
eV|Electronvolts|1.602176634e-19|ev,electronvolt,electronvolts
keV|Kiloelectronvolts|1.602176634e-16|kev
MeV|Megaelectronvolts|1.602176634e-13|mev
GeV|Gigaelectronvolts|1.602176634e-10|gev
erg|Ergs|1e-07|erg,ergs
thm|Therms|105480400.0|thm,therm,therms
ft·lbf|Foot-Pounds|1.3558179483314004|ftlb,ftlbf,foot pound,foot pounds
TNT|Tons of TNT|4184000000.0|tnt
POWER
W|Watts|1.0|w,watt,watts
mW|Milliwatts|0.001|mw,milliwatt,milliwatts
kW|Kilowatts|1000.0|kw,kilowatt,kilowatts
MW|Megawatts|1000000.0|MW,Mw,megawatt,megawatts
GW|Gigawatts|1000000000.0|GW,gigawatt,gigawatts
PS|Metric horsepower|735.49875|PS,metric horsepower
BTU/h|BTU per hour|0.29307107017222|btu/h,btu/hr,btuh
ELECTRIC_CURRENT
A|Amperes|1.0|a,amp,amps,ampere,amperes
mA|Milliamperes|0.001|ma,milliamp,milliamps,milliampere,milliamperes
MA|Megaamperes|1000000.0|MA,megaamp,megaamps
µA|Microamperes|1e-06|ua,µa,μa,microamp,microamps
kA|Kiloamperes|1000.0|kA,kiloamp,kiloamps,kiloampere,kiloamperes
VOLTAGE
V|Volts|1.0|v,volt,volts
mV|Millivolts|0.001|mv,millivolt,millivolts
kV|Kilovolts|1000.0|kv,kilovolt,kilovolts
MV|Megavolts|1000000.0|MV,megavolt,megavolts
µV|Microvolts|1e-06|uv,µv,μv,microvolt,microvolts
RESISTANCE
Ω|Ohms|1.0|ω,ohm,ohms
mΩ|Milliohms|0.001|mω,milliohm,milliohms
kΩ|Kilohms|1000.0|kω,kohm,kohms,kilohm,kilohms,kiloohm,kiloohms
MΩ|Megohms|1000000.0|MΩ,megohm,megohms
µΩ|Microohms|1e-06|µω,μω,microohm,microohms
ELECTRIC_CHARGE
As|Coulombs|1.0|as,coulomb,coulombs
Ah|Ampere hours|3600.0|ah,amphour,amphours
mAh|Milliampere hours|3.6|mah,milliamphour,milliamphours
MAh|Megaampere hours|3600000000.0|MAh
FREQUENCY
Hz|Hertz|1.0|hz,hertz
kHz|Kilohertz|1000.0|khz,kilohertz
MHz|Megahertz|1000000.0|mhz,megahertz
GHz|Gigahertz|1000000000.0|ghz,gigahertz
bpm|Beats per minute|0.016666666666666666|bpm
VOLUME
UK gal|UK gallons|0.00454609|ukgal,ukgallon,ukgallons,imperial gallon,imperial gallons
UK qt|UK quarts|0.0011365225|ukqt,ukquart,ukquarts,imperial quart,imperial quarts
UK pt|UK pints|0.00056826125|ukpt,ukpint,ukpints,imperial pint,imperial pints
UK fl oz|UK fluid ounces|2.84130625e-05|ukfloz
UK tbsp|UK tablespoons|1.7758164062499998e-05|uktbsp,imperial tablespoon,imperial tablespoons
UK tsp|UK teaspoons|5.919388020833333e-06|uktsp,imperial teaspoon,imperial teaspoons
POWER
hp|Horsepower|745.6998715822702|hp,horsepower
ENERGY
BTU|British thermal units|1055.05585262|btu
FREQUENCY
rpm|Revolutions per minute|0.016666666666666666|rpm
rps|Revolutions per second|1.0|rps,rev/s
rad/s|Radians per second|0.15915494309189535|rad/s
FORCE
lbf|Pounds force|4.4482216152605|lbf,poundforce
pdl|Poundals|0.138254954376|pdl,poundal,poundals
PRESSURE
ksi|KSI|6894757.293168|ksi
CAPACITANCE
F|Farads|1.0|farad,farads
mF|Millifarads|0.001|mF,millifarad,millifarads
µF|Microfarads|1e-06|uf,µf,μf,microfarad,microfarads
nF|Nanofarads|1e-09|nf,nanofarad,nanofarads
pF|Picofarads|1e-12|pf,picofarad,picofarads
INDUCTANCE
H|Henries|1.0|henry,henries,henrys
mH|Millihenries|0.001|mH,millihenry,millihenries,millihenrys
µH|Microhenries|1e-06|uh,µh,μh,microhenry,microhenries,microhenrys
CONDUCTANCE
S|Siemens|1.0|siemens
mS|Millisiemens|0.001|millisiemens
µS|Microsiemens|1e-06|microsiemens
MAGNETIC_FLUX
Wb|Webers|1.0|wb,weber,webers
mWb|Milliwebers|0.001|mwb,milliweber,milliwebers
MAGNETIC_FLUX_DENSITY
T|Teslas|1.0|tesla,teslas
mT|Milliteslas|0.001|mT,millitesla,milliteslas
µT|Microteslas|1e-06|µt,μt,microtesla,microteslas
G|Gauss|0.0001|gauss
TORQUE
N·m|Newton meters|1.0|Nm,newtonmeter,newtonmeters,newton meter,newton meters,newton metre,newton metres
lb·ft|Pound feet|1.3558179483314004|lbft,lb ft,lbf ft,pound foot,pound feet
lb·in|Pound inches|0.1129848290276167|lbin
oz·in|Ounce inches|0.00706155176214271|ozin
SUBSTANCE
mol|Moles|1.0|mol,mole,moles
mmol|Millimoles|0.001|mmol,millimole,millimoles
µmol|Micromoles|1e-06|umol,µmol,μmol,micromole,micromoles
nmol|Nanomoles|1e-09|nmol,nanomole,nanomoles
"""
