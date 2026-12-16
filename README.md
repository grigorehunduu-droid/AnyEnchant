# AnyEnchant

Put **any enchantment on any item** - and it actually does something:
Infinity on a sword, Riptide on boots, Density / Wind Burst on any weapon (mace smash + bounce),
Fire Aspect on a pickaxe, Looting on an axe, Quick Charge on food, Frost Walker anywhere, and more.

- `/cench <enchant> [level]` - enchant the item in your hand (any level)
- `/cench remove <enchant>`
- `/cench gift <player> [force]` - random magic item gift
- `/cench reload`

Permission: `anyenchant.admin` (op by default).
Also: special enchanted books drop on death, and anvils can apply any book to any item.
## Build

Needs **JDK 25** and the Paper 26.2 server jar (or `paper-api` 26.2).

```
javac --release 25 -encoding UTF-8 -cp paper-26.2.jar;libraries/* -d build src/**/*.java
copy src\*.yml build\
jar --create --file AnyEnchant-1.0.0.jar -C build .
```

Or grab the ready jar from **Releases**, drop it in `plugins/` and restart.
Made for **Paper 26.2**.
