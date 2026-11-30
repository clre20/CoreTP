package clre20.coreTP.teleport;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

import java.util.EnumSet;
import java.util.Set;

/** 落點安全判斷。呼叫前必須確定該區塊已載入。 */
public final class Safety {

    private static final Set<Material> DANGEROUS_GROUND = EnumSet.of(
            Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CACTUS,
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.SWEET_BERRY_BUSH, Material.POWDER_SNOW,
            Material.POINTED_DRIPSTONE, Material.WITHER_ROSE);

    private Safety() {
    }

    /** 腳下最多可以空幾格（摔落 3 格以內不會受傷）。 */
    private static final int MAX_DROP = 3;

    /**
     * 給家、地標、歷史位置、TPA 用的寬鬆檢查：不會窒息、不在岩漿或火裡、不在虛空，
     * 而且腳下 {@value #MAX_DROP} 格內有實心方塊或水（家設在半空中、區塊被改掉時不會直接摔死）。
     */
    public static boolean isSafeDestination(Location loc) {
        if (loc.getWorld() == null || loc.getY() < loc.getWorld().getMinHeight()
                || loc.getY() >= loc.getWorld().getMaxHeight()) {
            return false;
        }
        Block feet = loc.getBlock();
        Block head = feet.getRelative(BlockFace.UP);
        if (burns(feet.getType()) || burns(head.getType())) {
            return false;
        }
        if (feet.getType().isOccluding() || head.getType().isOccluding()) {
            return false;
        }
        // 往下找落腳點：實心方塊或水才算接得住。梯子、藤蔓等可攀爬方塊會慢慢往下滑，
        // 所以只是「繼續往下看、不算懸空」，底下仍要有落腳點，途中有岩漿或火一律不安全
        int min = loc.getWorld().getMinHeight();
        Block below = feet.getRelative(BlockFace.DOWN);
        int air = 0;
        for (int scanned = 0; scanned < 384 && below.getY() >= min; scanned++) {
            Material m = below.getType();
            if (burns(m)) {
                return false;
            }
            if (m.isSolid() || m == Material.WATER || m == Material.BUBBLE_COLUMN) {
                return true;
            }
            if (!org.bukkit.Tag.CLIMBABLE.isTagged(m) && ++air > MAX_DROP) {
                return false;
            }
            below = below.getRelative(BlockFace.DOWN);
        }
        return false;
    }

    /** 給隨機傳送用的嚴格檢查：腳下是實心且無害的方塊，身體兩格可通過。 */
    public static boolean isSafeStand(Block ground) {
        Material g = ground.getType();
        if (!g.isSolid() || DANGEROUS_GROUND.contains(g)) {
            return false;
        }
        Block feet = ground.getRelative(BlockFace.UP);
        Block head = feet.getRelative(BlockFace.UP);
        return clear(feet) && clear(head);
    }

    private static boolean clear(Block b) {
        return b.isPassable() && !b.isLiquid() && !DANGEROUS_GROUND.contains(b.getType());
    }

    private static boolean burns(Material m) {
        return m == Material.LAVA || m == Material.FIRE || m == Material.SOUL_FIRE;
    }
}
