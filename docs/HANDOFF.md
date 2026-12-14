# Traspaso de contexto – Vórtice 2 (2026-12-14)

Para continuar en un chat nuevo: pega "Continúa Vórtice 2, lee docs/HANDOFF.md y docs/V2.md en la rama v2 del repo Matt23444/V-rtice-".

## Usuario
Español neutro (sin modismos argentinos). Motorola g04s Android 14, netbook Windows 10 (Celeron N3060, 4 GB). Descarga las compilaciones desde GitHub Actions → Artifacts desde el teléfono. Cuenta GitHub: Matt23444.

## Decisiones
- App nueva "Vórtice 2" (com.vortice.app2), rama `v2`, minSdk 26 (Android 8+), diseño oscuro minimalista que sigue el tema del sistema.
- Prioridad: equilibrio fluidez / diseño / funciones. PC con las mismas funciones que Android (sin editor salvo que lo pida).
- Grabación: pausa, cuenta atrás, temporizador, galería, dibujar en pantalla, captura + acceso rápido (tile).
- Editor de video: recortar, extraer audio, añadir audio/música, capas de imagen y texto, filtros básicos, velocidad, algunas animaciones (Media3).
- Transmisión: modo H.264 ligero (/live fMP4 + MSE en el visor), YouTube también en PC (ffmpeg), calidad adaptable, QR para el enlace. IP oculta por defecto.
- Contrato técnico completo: docs/V2.md

## Estado
- HECHO: base v2 (rama v2), REC (rama v2-rec, CI verde, sin probar en dispositivo).
- PENDIENTE: UI (MainActivity con navegación Inicio/Galería/Editor/Ajustes, galería, PlayerActivity, EditorActivity; partir de origin/v2-rec), STREAM (FragMp4Muxer, /live, visor MSE, adaptativo, QrCode.kt, CfgStream.kt), WIN (paridad Windows + YouTube con ffmpeg + QR + tema).
- Luego: integrar ramas en v2, insertar QR en el panel (onStreamPanel), copiar viewer.html a windows/, CI verde, dar enlaces de descarga.
- Hacer las áreas de una en una (en paralelo se agota el límite de uso).
- Commits: terminar con "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>".
