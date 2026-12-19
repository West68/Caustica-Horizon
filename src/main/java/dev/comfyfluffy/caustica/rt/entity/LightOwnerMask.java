package dev.comfyfluffy.caustica.rt.entity;
/** Bit 2 is reserved for shadows from the local player's analytic held emitters only. */
public final class LightOwnerMask {
    public static final int HELD_SHADOW=4;
    /** 仅 Java 侧：手持光源的主人（本地玩家本体）。写入 EntityGeom.reserved.x，进 TLAS 前被截掉。 */
    public static final int OWNER=1<<8;
    public static int receiver(int ordinaryMask,boolean owner) {
        return receiver(ordinaryMask,owner,false);
    }
    /** selfShadow=true：主人保留 HELD_SHADOW 位参与手持光阴影，但仍标记为主人（不被自己的灯照亮）。 */
    public static int receiver(int ordinaryMask,boolean owner,boolean selfShadow) {
        if (!owner) return ordinaryMask | HELD_SHADOW;
        return selfShadow ? ordinaryMask | HELD_SHADOW | OWNER : ordinaryMask & ~HELD_SHADOW;
    }
    /** 主人：不挡自己灯光的旧路径（缺 HELD_SHADOW），或开启自身阴影后带 OWNER 标记。 */
    public static boolean owner(int mask) {
        return (mask & HELD_SHADOW) == 0 || (mask & OWNER) != 0;
    }
    private LightOwnerMask() {}
}
