# Layout-shift probe

Target: http://127.0.0.1:4173
Run: before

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
| desktop | interaction | 0.0103 | 4 | — |

## phone · files — 0.0113
- 5598 ms · 0.0113 · P.page-foot small faint 82,662→0,0

## desktop · overview — 0.0000
- 3444 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · files — 0.0080
- 3135 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860
- 4060 ms · 0.0066 · P.page-foot small faint 272,415→272,710
- 4072 ms · 0.0014 · P.page-foot small faint 272,710→272,648

## desktop · activity — 0.0000
- 3080 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · devices — 0.0000
- 3177 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · settings — 0.0000
- 3133 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860

## desktop · interaction — 0.0103
- 3134 ms · 0.0000 · svg.[object SVGAnimatedString] 122,860→139,860
- 4039 ms · 0.0066 · P.page-foot small faint 272,415→272,710
- 4055 ms · 0.0014 · P.page-foot small faint 272,710→272,648
- 6161 ms · 0.0023 · LABEL.search-field 1037,101→771,101; SPAN.num 1025,196→901,196; BUTTON.icon-btn sm 1003,104→737,104

Total CLS across routes: 0.0296