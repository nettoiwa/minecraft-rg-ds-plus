# Minecraft RG DS Plus Edition

[Русский](#1-описание) · [English](#english)

## 1. Описание

Ня~ Это **Minecraft RG DS Plus Edition** — кавайный, слегка безумный, но очень старательный двухэкранный порт **Minecraft Java 1.7.10 (Forge 1614)** специально для портативной консоли **Anbernic RG DS Plus** (RK3568, Mali-G52, BananaOS)!

Внутри:
- Нативная ARM64/NEON-оптимизация (`RGDS-render.jar` + `librgds_render.so`) и профиль `G1GC + C1` — стабильные **~30 FPS** и ускоренный запуск (`−31%`).
- Живая двухэкранная 3D-панорама с параллаксом в главном меню, кастомный логотип и аутентичный экран загрузки.
- Удобный нижний тач-экран с хотбаром, книгой рецептов, режимами стака (`ALL` / `:2` / `x1`), скроллом в креативе и кнопками действий.
- Очищенные консольные меню (`Options`, `Video Settings`, `Controls`) и починенные скриншоты (`F2` с `FBO 0`).

---

## 2. Скриншоты

| Главное меню | Геймплей |
| :---: | :---: |
| ![Главное меню — оба экрана](docs/dual-screen.png) | ![Геймплей — оба экрана](docs/dual-screen-game.png) |

| | |
| :---: | :---: |
| ![Живая консоль Anbernic RG DS Plus (1)](docs/console-1.jpg) | ![Живая консоль Anbernic RG DS Plus (2)](docs/console-2.jpg) |

<p align="center"><sub>моя консоль ^-_^</sub></p>

---

## 3. Установка

Порт **полностью самодостаточен** — ставить базовый `minecraftjava` из PortMaster **не нужно**. В архиве уже есть Forge 1614, нативные библиотеки ARM64, оптимизированный рендер, двухэкранный интерфейс и обложка. Рантаймы PortMaster (`zulu8` и `weston_pkg_0.2`) скачиваются автоматически при первом запуске (если на консоли есть интернет).

### Какие файлы нужны из оригинальной игры

Из-за авторских прав Mojang архив **не содержит** файлов самой игры. Тебе понадобятся из твоей копии **Minecraft Java 1.7.10**:

- `versions/1.7.10/1.7.10.jar`
- `assets/`
- `libraries/`

### Как установить

1. Скачай **`Minecraft-RG-DS-Plus-Edition.zip`** из раздела **Releases** на GitHub.
2. Распакуй содержимое архива прямо в папку `/roms/ports/` на SD-карте консоли.
3. Скопируй свои файлы оригинального **Minecraft 1.7.10** (`versions/1.7.10/1.7.10.jar`, `assets/`, `libraries/`) в папку `/roms/ports/minecraftjava/.minecraft/`.
4. Обнови список игр в BananaOS и запускай **Minecraft RG DS Plus Edition**!

*(При самом первом запуске игра сгенерирует кеш классов Java `classes.jsa` — это займёт несколько секунд и ускорит все последующие запуски.)*

### Управление

| Кнопка / Сенсор | Действие |
|---|---|
| **Левый стик** | Движение (`WASD`) |
| **L3** | Присесть (`Shift`) |
| **Свайп по нижнему экрану** | Вращение камеры (работает и при зажатии атаки / блока) |
| **L1** / кнопка меча | Атака / ломать блок |
| **R1** / кнопка блока | Использовать / поставить блок |
| **Стрелка вверх (нижняя панель)** | Прыжок |
| **Крестовина ← / →** | Переключение слотов хотбара |
| **Крестовина ↑** | Скриншот (`F2`, в `.minecraft/rgds-forge/screenshots/`) |
| **Крестовина ↓** | Выбросить предмет (`Q`) |
| **X** | Список игроков (`Tab`) |
| **Start** | Пауза / Меню (`Esc`) |
| **Select / Back** | Смена вида камеры (`F5`) |
| **Сундук / Верстак (нижняя панель)** | Инвентарь / книга рецептов |
| **`ALL` / `:2` / `x1` в инвентаре** | Взять весь стак / половину / по 1 шт. |

---

<a id="english"></a>

# Minecraft RG DS Plus Edition (English)

## 1. Overview

Nyah~ This is **Minecraft RG DS Plus Edition** — a cute, slightly unhinged, but very dedicated dual-screen port of **Minecraft Java Edition 1.7.10 (Forge 1614)** made specifically for the **Anbernic RG DS Plus** handheld (RK3568, Mali-G52, BananaOS)!

What's inside:
- Native ARM64/NEON optimizations (`RGDS-render.jar` + `librgds_render.so`) and a tuned `G1GC + C1` JVM profile — stable **~30 FPS** and faster startup (`−31%`).
- Live dual-screen 3D panorama with parallax on the main menu, custom logo, and authentic early loading screen.
- Comfortable lower touchscreen with hotbar, recipe book, stack modes (`ALL` / `:2` / `x1`), Creative inventory scrolling, and action buttons.
- Cleaned-up console menus (`Options`, `Video Settings`, `Controls`) and fixed `F2` screenshots captured straight from `FBO 0`.

## 2. Screenshots

See the dual-screen screenshots and live console photos in the [Screenshots section above](#2-скриншоты).

## 3. Installation

This port is **fully self-contained** — you do **not** need to install the base `minecraftjava` port from PortMaster. The archive already includes Forge 1614, ARM64 native libraries, the optimized renderer, the dual-screen UI, and cover art. PortMaster runtimes (`zulu8` and `weston_pkg_0.2`) download automatically on first launch (when connected to the internet).

### Required files from the original game

Due to Mojang's copyright, the archive does **not** include game assets. You need these files from your own copy of **Minecraft Java 1.7.10**:

- `versions/1.7.10/1.7.10.jar`
- `assets/`
- `libraries/`

### How to install

1. Download **`Minecraft-RG-DS-Plus-Edition.zip`** from the GitHub **Releases** page.
2. Extract the archive directly into `/roms/ports/` on your console's SD card.
3. Copy your original **Minecraft 1.7.10** files (`versions/1.7.10/1.7.10.jar`, `assets/`, `libraries/`) into `/roms/ports/minecraftjava/.minecraft/`.
4. Refresh your games list in BananaOS and launch **Minecraft RG DS Plus Edition**!

*(On the very first launch, Java will generate the `classes.jsa` class archive — it takes a few seconds and speeds up all future launches.)*

### Controls

| Button / Touch | Action |
|---|---|
| **Left stick** | Move (`WASD`) |
| **L3** | Sneak (`Shift`) |
| **Swipe on lower screen** | Look / camera (also works while holding Attack / Use) |
| **L1** / sword button | Attack / break block |
| **R1** / brick button | Use / place block |
| **Up arrow (lower panel)** | Jump |
| **D-Pad ← / →** | Switch hotbar slots |
| **D-Pad ↑** | Screenshot (`F2`, saved to `.minecraft/rgds-forge/screenshots/`) |
| **D-Pad ↓** | Drop item (`Q`) |
| **X** | Player list (`Tab`) |
| **Start** | Pause / Menu (`Esc`) |
| **Select / Back** | Toggle camera view (`F5`) |
| **Chest / Table (lower panel)** | Inventory / recipe book |
| **`ALL` / `:2` / `x1` in inventory** | Pick full stack / half / 1 item |
