package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonValue;

import java.util.Map;

/**
 * Gandi 瓦片地图扩展（gandiTilemap_*）的 Java 实现：语义对照开源源码
 * vm/src/extensions/gandi_tilemap/index.js 与 engine/tilemap/（manager/grid/tilemap）。
 *
 * <p>坐标语义（正交地图）：
 * <ul>
 *   <li>toMap：舞台坐标 → 地图坐标。dx = x − 地图角色 x；mx = originX + dx ÷ sx；
 *       my = originY − dy ÷ sy（y 轴翻转）；origin 是地图正中；sx/sy 是地图角色的渲染倍数。</li>
 *   <li>cellAt：floor(mx ÷ tileWidth)、floor(my ÷ tileHeight)。</li>
 *   <li>cellPoint：格中心 (c+0.5, r+0.5) 反变换回舞台坐标。</li>
 * </ul>
 * 标签位：位 0 实心（_solid_）、位 1 平台（_platform_）、位 2+ 自定义标签按名单次序；
 * tagsAtCell 只统计 collide 图层的并集。
 * 本轮覆盖作品使用面（秋夜水镇2 等）：cellAt / tileAt / isTagAt / cellPoint / isTile /
 * tileCount / cellUnder 与全部菜单透传；编辑与寻路类积木暂未实现（保持 unsupported 可见）。
 */
public final class GandiTilemapExtension implements BlockExtension {
    private static final int INDEX_MASK = 0xFFFF;
    private static final int SLOT_SHIFT = 16;
    private static final int SLOT_MASK = 0x3F;

    @Override
    public void register(BlockRegistry registry) {
        for (String menu : new String[]{"layers", "tags", "terrains", "whos", "axes", "xys", "dirs",
            "sides", "aligns", "turns", "touchEvents", "tileProps", "hitProps", "markerProps",
            "markerTypes", "regionEvents", "lists", "targets", "sprites", "tileProps2"}) {
            String opcode = "gandiTilemap_menu_" + menu;
            registry.reporter(opcode, context -> firstField(context));
        }
        registry.reporter("gandiTilemap_cellAt", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return 0;
            double[] cell = cellAtStage(context, map,
                context.number("X"), context.number("Y"));
            return "row".equalsIgnoreCase(context.text("AXIS")) ? cell[1] : cell[0];
        });
        registry.reporter("gandiTilemap_tileAt", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return "";
            Sb3Project.TileLayer layer = map.layer(context.text("LAYER"));
            if (layer == null) return "";
            int cell = layer.get((int) Math.floor(context.number("COL")), (int) Math.floor(context.number("ROW")));
            return tileName(map, cell);
        });
        registry.reporter("gandiTilemap_isTagAt", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return Boolean.FALSE;
            double[] cell = cellAtStage(context, map,
                context.number("X"), context.number("Y"));
            int bit = map.tagBit(context.text("TAG"));
            if (bit < 0) return Boolean.FALSE;
            return (map.tagsAtCell((int) cell[0], (int) cell[1]) & (1 << bit)) != 0;
        });
        registry.reporter("gandiTilemap_cellPoint", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return 0;
            double[] stage = cellPointStage(context, map,
                context.number("COL"), context.number("ROW"));
            return "y".equalsIgnoreCase(context.text("XY")) ? stage[1] : stage[0];
        });
        registry.reporter("gandiTilemap_isTile", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return Boolean.FALSE;
            Sb3Project.TileLayer layer = map.layer(context.text("LAYER"));
            if (layer == null) return Boolean.FALSE;
            int col = (int) Math.floor(context.number("COL"));
            int row = (int) Math.floor(context.number("ROW"));
            int have = layer.get(col, row);
            int want = cellOfTileName(map, context.text("TILE"));
            if (want < 0) return Boolean.FALSE;
            // 只比是哪块瓦片：翻转、染色不同也算同一块（Gandi isTile）。
            return (have & (INDEX_MASK | (SLOT_MASK << SLOT_SHIFT))) == (want & (INDEX_MASK | (SLOT_MASK << SLOT_SHIFT)));
        });
        registry.reporter("gandiTilemap_tileCount", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return 0;
            Sb3Project.TileLayer layer = map.layer(context.text("LAYER"));
            if (layer == null) return 0;
            int want = cellOfTileName(map, context.text("TILE"));
            if (want < 0) return 0;
            int count = 0;
            for (int col = 0; col < map.cols; col++) {
                for (int row = 0; row < map.rows; row++) {
                    if ((layer.get(col, row) & (INDEX_MASK | (SLOT_MASK << SLOT_SHIFT)))
                        == (want & (INDEX_MASK | (SLOT_MASK << SLOT_SHIFT)))) count++;
                }
            }
            return (double) count;
        });
        registry.reporter("gandiTilemap_cellUnder", context -> {
            Sb3Project.Tilemap map = mapOf(context);
            if (map == null) return 0;
            double[] cell = cellAtStage(context, map,
                context.target().x, context.target().y);
            return "row".equalsIgnoreCase(context.text("AXIS")) ? cell[1] : cell[0];
        });
        // 常用菜单名的别名注册：menu 透传按字段名取值，已由上方循环覆盖。
    }

    /** 菜单积木透传：fields 里第一个键的值（menu_layers → layers 字段等）。 */
    private static Object firstField(BlockRegistry.Context context) {
        JsonValue fields = context.block().get("fields");
        if (fields == null) return "";
        for (JsonValue value : fields) {
            if (value != null && value.size > 0 && !value.get(0).isNull()) {
                return Sb3Project.scalar(value.get(0));
            }
        }
        return "";
    }

    /** Gandi targetFor 语义：自己名下有地图就用自己，否则按 targets 顺序找第一个有地图的角色。 */
    private Sb3Project.Target mapTarget(BlockRegistry.Context context) {
        Sb3Project.Target self = context.target();
        if (self.tilemap != null) return self;
        for (Sb3Project.Target candidate : context.project().targets) {
            if (candidate.tilemap != null) return candidate;
        }
        return null;
    }

    private Sb3Project.Tilemap mapOf(BlockRegistry.Context context) {
        Sb3Project.Target mapTarget = mapTarget(context);
        return mapTarget == null ? null : mapTarget.tilemap;
    }

    /** 地图角色（渲染倍数取自它）与查询发起角色的坐标换算基准：Gandi 用地图角色做 mapTarget。 */
    private double[] cellAtStage(BlockRegistry.Context context, Sb3Project.Tilemap map, double x, double y) {
        Sb3Project.Target mapTarget = mapTarget(context);
        double[] mapPoint = toMap(mapTarget, map, x, y);
        return new double[]{
            Math.floor(mapPoint[0] / map.tileWidth),
            Math.floor(mapPoint[1] / map.tileHeight)};
    }

    /** Gandi toMap（正交）：舞台坐标 → 地图坐标，y 轴翻转。 */
    private double[] toMap(Sb3Project.Target mapTarget, Sb3Project.Tilemap map, double x, double y) {
        double sx = mapTarget.size * mapTarget.stretchX / 10000.0;
        double sy = mapTarget.size * mapTarget.stretchY / 10000.0;
        double dx = x - mapTarget.x;
        double dy = y - mapTarget.y;
        double direction = mapTarget.direction;
        if (direction != 90) {
            double angle = Math.toRadians(90 - direction);
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double rx = dx * cos + dy * sin;
            dy = dy * cos - dx * sin;
            dx = rx;
        }
        double originX = map.originX();
        double originY = map.originY();
        return new double[]{
            originX + (sx == 0 ? 0 : dx / sx),
            originY - (sy == 0 ? 0 : dy / sy)};
    }

    /** Gandi toStage 逆变换：格子中心（格内 0.5, 0.5）→ 舞台坐标。 */
    private double[] cellPointStage(BlockRegistry.Context context, Sb3Project.Tilemap map, double col, double row) {
        Sb3Project.Target mapTarget = mapTarget(context);
        double sx = mapTarget.size * mapTarget.stretchX / 10000.0;
        double sy = mapTarget.size * mapTarget.stretchY / 10000.0;
        double mx = (col + 0.5) * map.tileWidth;
        double my = (row + 0.5) * map.tileHeight;
        double originX = map.originX();
        double originY = map.originY();
        double dx = (mx - originX) * sx;
        double dy = -(my - originY) * sy;
        double direction = mapTarget.direction;
        if (direction != 90) {
            double angle = Math.toRadians(90 - direction);
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double rx = dx * cos - dy * sin;
            dy = dx * sin + dy * cos;
            dx = rx;
        }
        return new double[]{mapTarget.x + dx, mapTarget.y + dy};
    }

    /** 格子值 → 瓦片名：空格是空串，有名报名字，没名报瓦片号（Gandi _tileName / nameOf）。 */
    private static String tileName(Sb3Project.Tilemap map, int cell) {
        if (cell == 0) return "";
        Sb3Project.Tileset tileset = map.slots[(cell >>> SLOT_SHIFT) & SLOT_MASK];
        if (tileset == null) return "";
        return tileset.nameOf(cell & INDEX_MASK);
    }

    /** 瓦片名或号 → 格子值（Gandi _cell / indexOf）；空与「空」是 0，找不到是 -1。 */
    private static int cellOfTileName(Sb3Project.Tilemap map, String name) {
        if (name == null || name.isBlank() || "_empty_".equals(name)) return 0;
        for (Sb3Project.Tileset tileset : map.slots) {
            if (tileset == null) continue;
            for (Map.Entry<Integer, Sb3Project.TileMeta> entry : tileset.tiles.entrySet()) {
                if (entry.getValue().name().equals(name)) {
                    int slot = -1;
                    for (int i = 0; i < map.slots.length; i++) {
                        if (map.slots[i] == tileset) {
                            slot = i;
                            break;
                        }
                    }
                    if (slot >= 0) return (slot << SLOT_SHIFT) | entry.getKey();
                }
            }
        }
        try {
            int index = (int) Double.parseDouble(name.trim());
            if (index >= 1 && index <= INDEX_MASK) {
                for (Sb3Project.Tileset tileset : map.slots) {
                    if (tileset != null && tileset.tiles.containsKey(index)) {
                        int slot = -1;
                        for (int i = 0; i < map.slots.length; i++) {
                            if (map.slots[i] == tileset) {
                                slot = i;
                                break;
                            }
                        }
                        if (slot >= 0) return (slot << SLOT_SHIFT) | index;
                    }
                }
            }
        } catch (NumberFormatException ignored) {
        }
        return -1;
    }
}
