# Layout-shift probe

Target: http://127.0.0.1:4173
Run: warm-persisted

| viewport | route | CLS | shifts | loaded heading |
| --- | --- | --- | --- | --- |
| phone | overview | 0.0000 | 0 | STUDIO-PC |
| phone | files | 0.0113 | 1 | Files |
| phone | activity | 0.0000 | 0 | Activity |
| phone | devices | 0.0000 | 0 | Devices |
| phone | settings | 0.0000 | 0 | Settings |
| desktop | overview | 0.0000 | 1 | STUDIO-PC |
| desktop | files | 0.0080 | 3 | Files |
| desktop | activity | 0.0000 | 1 | Activity |
| desktop | devices | 0.0000 | 1 | Devices |
| desktop | settings | 0.0000 | 1 | Settings |
| desktop | interaction | 0.0207 | 5 | — |

## phone · files — 0.0113
- 4910 ms · 0.0113 · P.page-foot small faint 82,662→0,0

## desktop · overview — 0.0000
- 3130 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · files — 0.0080
- 3105 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860
- 3953 ms · 0.0066 · P.page-foot small faint 273,415→273,711
- 3959 ms · 0.0014 · P.page-foot small faint 273,711→273,649

## desktop · activity — 0.0000
- 3062 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · devices — 0.0000
- 3065 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · settings — 0.0000
- 3100 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · interaction — 0.0207
- 3041 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860
- 3910 ms · 0.0068 · P.page-foot small faint 273,415→273,710
- 3916 ms · 0.0014 · P.page-foot small faint 273,710→273,649
- 3970 ms · 0.0052 · P.page-foot small faint 272,648→272,415
- 6118 ms · 0.0073 · P. 691,273→558,273; LABEL.search-field 1037,101→771,101; SPAN.empty-art 908,187→775,187; H3. 870,244→737,244; BUTTON.btn btn-sm 895,319→762,319

Total CLS across routes: 0.0400