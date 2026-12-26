# Open Source Software Notice

Aleeve Atlas incorporates ideas, algorithms, and precomputed data derived from the following open-source software:

---

## Diorama

* **Author / Copyright**: Copyright (c) 2026 Dara Adedeji
* **License**: MIT License
* **Usage in Aleeve Atlas**:
  * South-to-north 2.5D orthographic oblique projection (`IsoProjection`), ray-traced surface shading, water depth absorption, corner ambient occlusion, depth outlines, and color grading (`IsoTileBaker`).
  * Precomputed Minecraft 26.4 vanilla block texture color table (`src/main/resources/aleeve_atlas/iso/vanilla_looks.dat`) and its binary reader (`IsoVanillaTable`, `IsoBlockLooks`), used to keep 2.5D map colors consistent across players regardless of resource packs.
  * Surface-shell buried-block stripping concept for compact 3D chunk storage and client-to-client relay sync (`IsoChunkShell`).

### MIT License

```text
MIT License

Copyright (c) 2026 Dara Adedeji

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
