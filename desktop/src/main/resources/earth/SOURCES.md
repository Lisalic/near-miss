# Earth imagery

`ne2/{x}_{y}.jpg` are the 32 level-2 tiles (256×256, EPSG:4326, TMS: x = 0..7 from 180°W in 45° steps,
y = 0..3 from 90°S in 45° steps) of **Natural Earth II** shaded relief (`NE2_HR_LC_SR_W_DR`, recoloured),
copied unchanged from the CesiumJS distribution
(`Assets/Textures/NaturalEarthII/2/`).

Natural Earth raster data is in the **public domain** ("Free vector and raster map data @ naturalearthdata.com",
terms: https://www.naturalearthdata.com/about/terms-of-use/; see the CesiumJS LICENSE.md entry).

The app derives its stylised day and night textures from these tiles at start-up (`EarthTextures.java`);
no imagery is downloaded at run time.

`city-lights.png` (2048×1024, 8-bit gray, equirectangular) is the brightness of artificial light at night, taken from
NASA's **Black Marble 2016** (`VIIRS_Black_Marble`, Suomi NPP VIIRS). Imagery: NASA Worldview / GIBS, part of NASA's
Earth Science Data and Information System (ESDIS). NASA content is generally not subject to copyright in the United
States (https://www.nasa.gov/nasa-brand-center/images-and-media/); NASA does not endorse this app.
Downloaded on 2026-12-26 from

    https://gibs.earthdata.nasa.gov/wms/epsg4326/best/wms.cgi?SERVICE=WMS&REQUEST=GetMap&VERSION=1.3.0&LAYERS=VIIRS_Black_Marble&STYLES=&CRS=EPSG:4326&BBOX=-90,-180,90,180&WIDTH=2048&HEIGHT=1024&FORMAT=image/png&TIME=2016-01-01

The bluish land was removed by setting each pixel to `clip((red − 0.74 × blue − 3) × 3.2, 0, 255)`.
