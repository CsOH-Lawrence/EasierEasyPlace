package ses.csoh.easiereasyplace.gui;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import ses.csoh.easiereasyplace.config.EepConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A compact inventory/JEI-inspired block selector with live search, mouse-wheel pagination,
 * selected-item highlights, and one-click reset to defaults.
 */
public final class BlockPickerScreen extends Screen {
    private static final int COLUMNS = 9;
    private static final int ROWS = 5;
    private static final int SLOT_SIZE = 20;
    private static final int PAGE_SIZE = COLUMNS * ROWS;
    private static final int PANEL_WIDTH = COLUMNS * SLOT_SIZE + 16; // 196px
    private static final int PANEL_GAP = 14;
    private static final int PANEL_TOP = 24;
    private static final int PANEL_HEIGHT = 176;
    private static final int GRID_Y = 70;

    private final Screen parent;
    private final PickerMode mode;
    private String search = "";
    private int selectedPage;
    private int cataloguePage;
    private int leftPanelX;
    private int rightPanelX;
    private int leftGridX;
    private int rightGridX;
    private EditBox searchBox;
    private Button leftPrevBtn;
    private Button leftNextBtn;
    private Button rightPrevBtn;
    private Button rightNextBtn;
    private final List<Button> slotButtons = new ArrayList<>();
    private List<Block> selectedBlocks = List.of();
    private Set<String> selectedIdSet = Set.of();
    private List<Block> visibleCatalogue = List.of();

    public BlockPickerScreen(Screen parent, PickerMode mode) {
        super(Component.translatable(mode.titleKey));
        this.parent = parent;
        this.mode = mode;
    }

    @Override
    protected void init() {
        int totalWidth = PANEL_WIDTH * 2 + PANEL_GAP;
        this.leftPanelX = Math.max(8, (this.width - totalWidth) / 2);
        this.rightPanelX = this.leftPanelX + PANEL_WIDTH + PANEL_GAP;
        this.leftGridX = this.leftPanelX + 8;
        this.rightGridX = this.rightPanelX + 8;

        this.searchBox = this.addRenderableWidget(new EditBox(
                this.font, this.rightPanelX + 8, 46, PANEL_WIDTH - 36, 16,
                Component.translatable("easiereasyplace.gui.picker.search")));
        this.searchBox.setValue(this.search);
        this.searchBox.setHint(Component.translatable("easiereasyplace.gui.picker.searchHint"));
        this.searchBox.setResponder(value -> {
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            if (!normalized.equals(this.search)) {
                this.search = normalized;
                this.cataloguePage = 0;
                refreshListsAndSlotButtons();
            }
        });

        this.addRenderableWidget(Button.builder(Component.literal("×"), button -> {
            this.searchBox.setValue("");
            this.search = "";
            this.cataloguePage = 0;
            refreshListsAndSlotButtons();
        }).bounds(this.rightPanelX + PANEL_WIDTH - 24, 46, 16, 16).build());

        this.addRenderableWidget(Button.builder(Component.translatable("easiereasyplace.gui.picker.reset"), button -> resetDefaults())
                .bounds(this.leftPanelX + 8, 46, 86, 16).build());
        this.addRenderableWidget(Button.builder(Component.translatable("easiereasyplace.gui.picker.clear"), button -> clearAll())
                .bounds(this.leftPanelX + 102, 46, 86, 16).build());

        int pagerY = PANEL_TOP + PANEL_HEIGHT - 24;
        this.leftPrevBtn = this.addRenderableWidget(Button.builder(Component.literal("‹"), button -> {
            this.selectedPage = Math.max(0, this.selectedPage - 1);
            refreshSlotButtonsOnly();
        }).bounds(this.leftPanelX + 8, pagerY, 22, 18).build());
        this.leftNextBtn = this.addRenderableWidget(Button.builder(Component.literal("›"), button -> {
            this.selectedPage = Math.min(lastSelectedPage(), this.selectedPage + 1);
            refreshSlotButtonsOnly();
        }).bounds(this.leftPanelX + PANEL_WIDTH - 30, pagerY, 22, 18).build());

        this.rightPrevBtn = this.addRenderableWidget(Button.builder(Component.literal("‹"), button -> {
            this.cataloguePage = Math.max(0, this.cataloguePage - 1);
            refreshSlotButtonsOnly();
        }).bounds(this.rightPanelX + 8, pagerY, 22, 18).build());
        this.rightNextBtn = this.addRenderableWidget(Button.builder(Component.literal("›"), button -> {
            this.cataloguePage = Math.min(lastCataloguePage(), this.cataloguePage + 1);
            refreshSlotButtonsOnly();
        }).bounds(this.rightPanelX + PANEL_WIDTH - 30, pagerY, 22, 18).build());

        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> this.onClose())
                .bounds(this.width / 2 - 50, PANEL_TOP + PANEL_HEIGHT + 8, 100, 20).build());

        refreshListsAndSlotButtons();
    }

    private void refreshListsAndSlotButtons() {
        this.selectedBlocks = getConfiguredBlocks();
        this.selectedIdSet = new HashSet<>(configuredIds());
        this.visibleCatalogue = getFilteredCatalogue();
        this.selectedPage = Math.min(this.selectedPage, lastSelectedPage());
        this.cataloguePage = Math.min(this.cataloguePage, lastCataloguePage());
        refreshSlotButtonsOnly();
    }

    private void refreshSlotButtonsOnly() {
        for (Button btn : this.slotButtons) {
            this.removeWidget(btn);
        }
        this.slotButtons.clear();

        int leftOffset = this.selectedPage * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE && leftOffset + index < this.selectedBlocks.size(); index++) {
            Block block = this.selectedBlocks.get(leftOffset + index);
            Button btn = this.addRenderableWidget(Button.builder(Component.empty(), button -> removeBlock(block))
                    .bounds(slotX(this.leftGridX, index), slotY(index), 18, 18).build());
            this.slotButtons.add(btn);
        }

        int rightOffset = this.cataloguePage * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE && rightOffset + index < this.visibleCatalogue.size(); index++) {
            Block block = this.visibleCatalogue.get(rightOffset + index);
            Button btn = this.addRenderableWidget(Button.builder(Component.empty(), button -> toggleCatalogueBlock(block))
                    .bounds(slotX(this.rightGridX, index), slotY(index), 18, 18).build());
            this.slotButtons.add(btn);
        }

        this.leftPrevBtn.active = this.selectedPage > 0;
        this.leftNextBtn.active = this.selectedPage < lastSelectedPage();
        this.rightPrevBtn.active = this.cataloguePage > 0;
        this.rightNextBtn.active = this.cataloguePage < lastCataloguePage();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0.0D && mouseY >= PANEL_TOP && mouseY <= PANEL_TOP + PANEL_HEIGHT) {
            int delta = scrollY > 0 ? -1 : 1;
            if (mouseX >= this.leftPanelX && mouseX <= this.leftPanelX + PANEL_WIDTH) {
                int next = Math.clamp(this.selectedPage + delta, 0, lastSelectedPage());
                if (next != this.selectedPage) {
                    this.selectedPage = next;
                    refreshSlotButtonsOnly();
                }
                return true;
            }
            if (mouseX >= this.rightPanelX && mouseX <= this.rightPanelX + PANEL_WIDTH) {
                int next = Math.clamp(this.cataloguePage + delta, 0, lastCataloguePage());
                if (next != this.cataloguePage) {
                    this.cataloguePage = next;
                    refreshSlotButtonsOnly();
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float tickProgress) {
        this.renderBackground(graphics, mouseX, mouseY, tickProgress);

        graphics.fill(this.leftPanelX, PANEL_TOP, this.leftPanelX + PANEL_WIDTH, PANEL_TOP + PANEL_HEIGHT, 0xE6142030);
        graphics.fill(this.rightPanelX, PANEL_TOP, this.rightPanelX + PANEL_WIDTH, PANEL_TOP + PANEL_HEIGHT, 0xE6142030);
        graphics.renderOutline(this.leftPanelX, PANEL_TOP, PANEL_WIDTH, PANEL_HEIGHT, 0xFF5D84AD);
        graphics.renderOutline(this.rightPanelX, PANEL_TOP, PANEL_WIDTH, PANEL_HEIGHT, 0xFF5D84AD);

        graphics.drawCenteredString(this.font, this.title, this.width / 2, 9, 0xFFFFFFFF);
        graphics.drawString(this.font, Component.translatable(mode.leftTitleKey), this.leftPanelX + 8, 32, 0xFFE5D39A);
        String limitLabel = this.selectedBlocks.size() + "/" + this.mode.maximumEntries;
        graphics.drawString(this.font, Component.literal(limitLabel),
                this.leftPanelX + PANEL_WIDTH - 8 - this.font.width(limitLabel), 32, 0xFFB8C4D4);

        graphics.drawString(this.font, Component.translatable("easiereasyplace.gui.picker.catalogue"),
                this.rightPanelX + 8, 32, 0xFFB8D7FF);
        String matchCount = String.valueOf(this.visibleCatalogue.size());
        graphics.drawString(this.font, Component.literal(matchCount),
                this.rightPanelX + PANEL_WIDTH - 8 - this.font.width(matchCount), 32, 0xFFB8C4D4);

        int pagerTextY = PANEL_TOP + PANEL_HEIGHT - 19;
        graphics.drawCenteredString(this.font, Component.literal(pageText(this.selectedPage, lastSelectedPage())),
                this.leftPanelX + PANEL_WIDTH / 2, pagerTextY, 0xFFB8C4D4);
        graphics.drawCenteredString(this.font, Component.literal(pageText(this.cataloguePage, lastCataloguePage())),
                this.rightPanelX + PANEL_WIDTH / 2, pagerTextY, 0xFFB8C4D4);

        super.render(graphics, mouseX, mouseY, tickProgress);
        drawSlots(graphics, mouseX, mouseY, this.leftGridX, this.selectedBlocks, this.selectedPage, true);
        drawSlots(graphics, mouseX, mouseY, this.rightGridX, this.visibleCatalogue, this.cataloguePage, false);
    }

    private void drawSlots(GuiGraphics graphics, int mouseX, int mouseY, int gridX, List<Block> blocks,
                           int page, boolean removable) {
        int offset = page * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE && offset + index < blocks.size(); index++) {
            int sx = slotX(gridX, index);
            int sy = slotY(index);
            Block block = blocks.get(offset + index);
            String id = BuiltInRegistries.BLOCK.getKey(block).toString();
            boolean alreadySelected = !removable && this.selectedIdSet.contains(id);
            if (alreadySelected) {
                graphics.fill(sx + 1, sy + 1, sx + 17, sy + 17, 0x5539D353);
                graphics.renderOutline(sx, sy, 18, 18, 0xFF4ADE80);
            }
            ItemStack stack = new ItemStack(block);
            graphics.renderItem(stack, sx + 1, sy + 1);
            if (removable && this.mode == PickerMode.FLUID_MATERIALS) {
                graphics.drawString(this.font, String.valueOf(offset + index + 1), sx + 2, sy + 1, 0xFFFFE082);
            }
            if (mouseX >= sx && mouseX < sx + 18 && mouseY >= sy && mouseY < sy + 18) {
                graphics.renderTooltip(this.font, stack, mouseX, mouseY);
                if (removable) {
                    graphics.drawString(this.font, "×", sx + 11, sy, 0xFFFF7777);
                } else if (alreadySelected) {
                    graphics.drawString(this.font, "✓", sx + 11, sy, 0xFF77FF77);
                } else {
                    graphics.drawString(this.font, "+", sx + 11, sy, 0xFF77FF77);
                }
            }
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void toggleCatalogueBlock(Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        List<String> ids = configuredIds();
        if (ids.contains(id)) {
            ids.remove(id);
        } else {
            if (ids.size() >= this.mode.maximumEntries) {
                return;
            }
            ids.add(id);
        }
        EasierEasyPlaceClient.CONFIG.save();
        refreshListsAndSlotButtons();
    }

    private void removeBlock(Block block) {
        configuredIds().remove(BuiltInRegistries.BLOCK.getKey(block).toString());
        EasierEasyPlaceClient.CONFIG.save();
        refreshListsAndSlotButtons();
    }

    private void resetDefaults() {
        if (this.mode == PickerMode.WHITELIST) {
            EasierEasyPlaceClient.CONFIG.protectedBlockIds = EepConfig.defaultProtectedBlockIds();
        } else {
            EasierEasyPlaceClient.CONFIG.fluidFillBlockIds = EepConfig.defaultFluidFillBlockIds();
        }
        EasierEasyPlaceClient.CONFIG.save();
        this.selectedPage = 0;
        refreshListsAndSlotButtons();
    }

    private void clearAll() {
        configuredIds().clear();
        EasierEasyPlaceClient.CONFIG.save();
        this.selectedPage = 0;
        refreshListsAndSlotButtons();
    }

    private List<String> configuredIds() {
        return this.mode == PickerMode.WHITELIST
                ? EasierEasyPlaceClient.CONFIG.protectedBlockIds
                : EasierEasyPlaceClient.CONFIG.fluidFillBlockIds;
    }

    private List<Block> getConfiguredBlocks() {
        List<Block> blocks = new ArrayList<>();
        for (String idString : configuredIds()) {
            ResourceLocation id = ResourceLocation.tryParse(idString);
            if (id == null) {
                continue;
            }
            Block block = BuiltInRegistries.BLOCK.get(id);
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

    private int slotX(int gridX, int index) {
        return gridX + (index % COLUMNS) * SLOT_SIZE;
    }

    private int slotY(int index) {
        return GRID_Y + (index / COLUMNS) * SLOT_SIZE;
    }

    public enum PickerMode {
        WHITELIST("easiereasyplace.gui.picker.whitelist.title", "easiereasyplace.gui.picker.whitelist.left", 512),
        FLUID_MATERIALS("easiereasyplace.gui.picker.fluid.title", "easiereasyplace.gui.picker.fluid.left", 5);

        private final String titleKey;
        private final String leftTitleKey;
        private final int maximumEntries;

        PickerMode(String titleKey, String leftTitleKey, int maximumEntries) {
            this.titleKey = titleKey;
            this.leftTitleKey = leftTitleKey;
            this.maximumEntries = maximumEntries;
        }
    }
}
