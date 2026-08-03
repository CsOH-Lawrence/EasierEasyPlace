package ses.csoh.easiereasyplace.gui;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * A compact inventory/JEI-inspired block selector. The left grid is the saved list and the
 * searchable right grid is the block catalogue; click a right slot to add and a left slot to remove.
 */
public final class BlockPickerScreen extends Screen {
    private static final int COLUMNS = 9;
    private static final int ROWS = 4;
    private static final int SLOT_SIZE = 20;
    private static final int PAGE_SIZE = COLUMNS * ROWS;

    private final Screen parent;
    private final PickerMode mode;
    private String search = "";
    private int selectedPage;
    private int cataloguePage;
    private int leftX;
    private int rightX;
    private int gridY;
    private EditBox searchBox;
    private List<Block> selectedBlocks = List.of();
    private List<Block> visibleCatalogue = List.of();

    public BlockPickerScreen(Screen parent, PickerMode mode) {
        super(Component.literal(mode.title));
        this.parent = parent;
        this.mode = mode;
    }

    @Override
    protected void init() {
        int totalWidth = Math.min(472, this.width - 20);
        this.leftX = (this.width - totalWidth) / 2;
        this.rightX = this.leftX + 242;
        this.gridY = 66;
        this.selectedBlocks = getConfiguredBlocks();
        this.visibleCatalogue = getFilteredCatalogue();

        this.searchBox = this.addRenderableWidget(new EditBox(this.font, this.rightX + 6, 35, 218, 18,
                Component.literal("搜索方块")));
        this.searchBox.setValue(this.search);
        this.searchBox.setHint(Component.literal("按名称或 ID 搜索"));

        this.addRenderableWidget(Button.builder(Component.literal("搜索"), button -> {
            this.search = this.searchBox.getValue().trim().toLowerCase(Locale.ROOT);
            this.cataloguePage = 0;
            this.rebuildWidgets();
        }).bounds(this.rightX + 162, 55, 62, 16).build());
        this.addRenderableWidget(Button.builder(Component.literal("完成"), button -> this.onClose())
                .bounds(this.leftX + 74, 178, 80, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("‹"), button -> {
            this.selectedPage = Math.max(0, this.selectedPage - 1);
            this.rebuildWidgets();
        }).bounds(this.leftX + 6, 178, 22, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("›"), button -> {
            this.selectedPage = Math.min(lastSelectedPage(), this.selectedPage + 1);
            this.rebuildWidgets();
        }).bounds(this.leftX + 202, 178, 22, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("‹"), button -> {
            this.cataloguePage = Math.max(0, this.cataloguePage - 1);
            this.rebuildWidgets();
        }).bounds(this.rightX + 6, 178, 22, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("›"), button -> {
            this.cataloguePage = Math.min(lastCataloguePage(), this.cataloguePage + 1);
            this.rebuildWidgets();
        }).bounds(this.rightX + 202, 178, 22, 20).build());

        addSelectedSlotButtons();
        addCatalogueSlotButtons();
    }

    private void addSelectedSlotButtons() {
        int offset = this.selectedPage * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE && offset + index < this.selectedBlocks.size(); index++) {
            Block block = this.selectedBlocks.get(offset + index);
            this.addRenderableWidget(Button.builder(Component.empty(), button -> removeBlock(block))
                    .bounds(slotX(this.leftX, index), slotY(index), 18, 18).build());
        }
    }

    private void addCatalogueSlotButtons() {
        int offset = this.cataloguePage * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE && offset + index < this.visibleCatalogue.size(); index++) {
            Block block = this.visibleCatalogue.get(offset + index);
            this.addRenderableWidget(Button.builder(Component.empty(), button -> addBlock(block))
                    .bounds(slotX(this.rightX, index), slotY(index), 18, 18).build());
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float tickProgress) {
        this.extractMenuBackground(graphics);
        graphics.fill(this.leftX - 6, 26, this.leftX + 230, 204, 0xE0182638);
        graphics.fill(this.rightX - 6, 26, this.rightX + 230, 204, 0xE0182638);
        graphics.outline(this.leftX - 6, 26, 236, 178, 0xFF6688AA);
        graphics.outline(this.rightX - 6, 26, 236, 178, 0xFF6688AA);
        graphics.centeredText(this.font, this.title, this.width / 2, 10, 0xFFFFFF);
        graphics.text(this.font, Component.literal(mode.leftTitle), this.leftX, 36, 0xFFE5D39A);
        graphics.text(this.font, Component.literal("方块目录（点击添加）"), this.rightX, 36, 0xFFB8D7FF);
        graphics.text(this.font, Component.literal(mode.limitText(this.selectedBlocks.size())), this.leftX, 51, 0xFFB0B0B0);
        graphics.text(this.font, Component.literal(pageText(this.selectedPage, lastSelectedPage())), this.leftX + 31, 184, 0xFFB0B0B0);
        graphics.text(this.font, Component.literal(pageText(this.cataloguePage, lastCataloguePage())), this.rightX + 31, 184, 0xFFB0B0B0);

        super.extractRenderState(graphics, mouseX, mouseY, tickProgress);
        drawSlots(graphics, mouseX, mouseY, this.leftX, this.selectedBlocks, this.selectedPage, true);
        drawSlots(graphics, mouseX, mouseY, this.rightX, this.visibleCatalogue, this.cataloguePage, false);
    }

    private void drawSlots(GuiGraphicsExtractor graphics, int mouseX, int mouseY, int x, List<Block> blocks, int page,
                           boolean removable) {
        int offset = page * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE && offset + index < blocks.size(); index++) {
            int slotX = slotX(x, index);
            int slotY = slotY(index);
            Block block = blocks.get(offset + index);
            ItemStack stack = new ItemStack(block);
            graphics.item(stack, slotX + 1, slotY + 1);
            if (mouseX >= slotX && mouseX < slotX + 18 && mouseY >= slotY && mouseY < slotY + 18) {
                graphics.setTooltipForNextFrame(this.font, stack, mouseX, mouseY);
                graphics.text(this.font, removable ? "×" : "+", slotX + 12, slotY, removable ? 0xFFFF7777 : 0xFF77FF77);
            }
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(this.parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void addBlock(Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        List<String> ids = configuredIds();
        if (ids.contains(id) || ids.size() >= this.mode.maximumEntries) {
            return;
        }
        ids.add(id);
        EasierEasyPlaceClient.CONFIG.save();
        this.rebuildWidgets();
    }

    private void removeBlock(Block block) {
        configuredIds().remove(BuiltInRegistries.BLOCK.getKey(block).toString());
        EasierEasyPlaceClient.CONFIG.save();
        this.selectedPage = Math.min(this.selectedPage, lastSelectedPage());
        this.rebuildWidgets();
    }

    private List<String> configuredIds() {
        return this.mode == PickerMode.WHITELIST
                ? EasierEasyPlaceClient.CONFIG.protectedBlockIds
                : EasierEasyPlaceClient.CONFIG.fluidFillBlockIds;
    }

    private List<Block> getConfiguredBlocks() {
        List<Block> blocks = new ArrayList<>();
        for (String idString : configuredIds()) {
            Identifier id = Identifier.tryParse(idString);
            if (id == null) {
                continue;
            }
            Block block = BuiltInRegistries.BLOCK.get(id).map(reference -> reference.value()).orElse(Blocks.AIR);
            if (block != Blocks.AIR && block.asItem() != Items.AIR) {
                blocks.add(block);
            }
        }
        return blocks;
    }

    private List<Block> getFilteredCatalogue() {
        return BuiltInRegistries.BLOCK.stream()
                .filter(block -> block != Blocks.AIR && block.asItem() != Items.AIR)
                .filter(block -> matchesSearch(block, this.search))
                .sorted(Comparator.comparing(block -> BuiltInRegistries.BLOCK.getKey(block).toString()))
                .toList();
    }

    private static boolean matchesSearch(Block block, String search) {
        if (search.isEmpty()) {
            return true;
        }
        return block.getName().getString().toLowerCase(Locale.ROOT).contains(search)
                || BuiltInRegistries.BLOCK.getKey(block).toString().contains(search);
    }

    private int lastSelectedPage() {
        return Math.max(0, (this.selectedBlocks.size() - 1) / PAGE_SIZE);
    }

    private int lastCataloguePage() {
        return Math.max(0, (this.visibleCatalogue.size() - 1) / PAGE_SIZE);
    }

    private static String pageText(int page, int lastPage) {
        return (page + 1) + " / " + (lastPage + 1);
    }

    private int slotX(int x, int index) {
        return x + (index % COLUMNS) * SLOT_SIZE;
    }

    private int slotY(int index) {
        return this.gridY + (index / COLUMNS) * SLOT_SIZE;
    }

    public enum PickerMode {
        WHITELIST("方块保护白名单", "保护列表（点击移除）", 512),
        FLUID_MATERIALS("排流体填充物", "填充物（点击移除）", 5);

        private final String title;
        private final String leftTitle;
        private final int maximumEntries;

        PickerMode(String title, String leftTitle, int maximumEntries) {
            this.title = title;
            this.leftTitle = leftTitle;
            this.maximumEntries = maximumEntries;
        }

        private String limitText(int size) {
            return "已选 " + size + " / " + this.maximumEntries;
        }
    }
}
