package com.example.zapoc; // <- заміни на свій пакет з MDK, якщо він інший

import com.mojang.blaze3d.matrix.MatrixStack;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.IVertexBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.client.gui.AbstractGui;
import net.minecraft.client.renderer.IRenderTypeBuffer;
import net.minecraft.client.renderer.RenderTypeLookup;
import net.minecraft.client.renderer.model.IBakedModel;
import net.minecraft.client.renderer.model.ItemCameraTransforms;
import net.minecraft.client.renderer.tileentity.ItemStackTileEntityRenderer;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityClassification;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.monster.MonsterEntity;
import net.minecraft.entity.monster.ZombieEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.entity.projectile.ProjectileHelper;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompoundNBT;
import net.minecraft.util.ActionResult;
import net.minecraft.util.DamageSource;
import net.minecraft.util.Hand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvents;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.EntityRayTraceResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceContext;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraft.world.World;
import net.minecraft.world.biome.MobSpawnInfo;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.FOVUpdateEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.InputUpdateEvent;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingSpawnEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.world.BiomeLoadingEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.network.NetworkEvent;
import net.minecraftforge.fml.network.NetworkRegistry;
import net.minecraftforge.fml.network.simple.SimpleChannel;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.fml.RegistryObject;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Zombie Apocalypse (етап 1+3+4): тільки зомбі, зброя зі змінними деталями,
 * деталі видно на моделі, приціл (ADS) як у Ready or Not.
 * Уся логіка в одному файлі; моделі/текстури лежать у zapoc_resources.zip.
 */
@Mod(ZombieApocalypse.MODID)
public class ZombieApocalypse {
    public static final String MODID = "zapoc";

    // =====================================================================
    //  РЕЄСТР ПРЕДМЕТІВ
    // =====================================================================
    static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MODID);

    static final RegistryObject<Item> RIFLE = ITEMS.register("rifle", () -> new GunItem(
            new Item.Properties().tab(ItemGroup.TAB_COMBAT).stacksTo(1).setISTER(() -> GunRenderer::new)));
    static final RegistryObject<Item> AMMO = ITEMS.register("ammo",
            () -> new Item(new Item.Properties().tab(ItemGroup.TAB_COMBAT)));
    static final RegistryObject<Item> WRENCH = ITEMS.register("wrench",
            () -> new Item(new Item.Properties().tab(ItemGroup.TAB_COMBAT).stacksTo(1)));

    static final Map<Attachment, RegistryObject<Item>> ATT_ITEMS = new EnumMap<>(Attachment.class);

    static {
        for (Attachment a : Attachment.values()) {
            ATT_ITEMS.put(a, ITEMS.register(a.id, () -> new AttachmentItem(a)));
        }
    }

    // Мережа: один тип пакета (0 = постріл від стегна, 1 = постріл з прицілу, 2 = перезарядка)
    static final SimpleChannel NET = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MODID, "main"), () -> "1", "1"::equals, "1"::equals);

    static class Msg {
        final int action;

        Msg(int action) {
            this.action = action;
        }
    }

    public ZombieApocalypse() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(bus);
        bus.addListener(this::commonSetup);
        MinecraftForge.EVENT_BUS.register(this);
    }

    private void commonSetup(FMLCommonSetupEvent e) {
        NET.registerMessage(0, Msg.class,
                (m, buf) -> buf.writeByte(m.action),
                buf -> new Msg(buf.readByte()),
                (m, ctx) -> {
                    NetworkEvent.Context c = ctx.get();
                    c.enqueueWork(() -> {
                        ServerPlayerEntity p = c.getSender();
                        if (p != null) GunItem.handle(p, m.action);
                    });
                    c.setPacketHandled(true);
                });
    }

    // =====================================================================
    //  ЗАГАЛЬНІ ПОДІЇ: тільки зомбі + захист від ламання блоків зброєю
    // =====================================================================
    @SubscribeEvent
    public void onCheckSpawn(LivingSpawnEvent.CheckSpawn e) {
        if (e.getEntity() instanceof MonsterEntity && !(e.getEntity() instanceof ZombieEntity)) {
            e.setResult(Event.Result.DENY);
        }
    }

    @SubscribeEvent
    public void onBiomeLoad(BiomeLoadingEvent e) {
        e.getSpawns().addSpawn(EntityClassification.MONSTER,
                new MobSpawnInfo.Spawners(EntityType.ZOMBIE, 120, 4, 8));
    }

    @SubscribeEvent
    public void onBreakSpeed(PlayerEvent.BreakSpeed e) {
        if (e.getPlayer().getMainHandItem().getItem() instanceof GunItem) e.setNewSpeed(0f);
    }

    @SubscribeEvent
    public void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock e) {
        if (e.getItemStack().getItem() instanceof GunItem) e.setCanceled(true);
    }

    // =====================================================================
    //  ДЕТАЛІ ЗБРОЇ
    // =====================================================================
    enum Slot {
        SIGHT, MAG, GRIP, MUZZLE;

        String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    enum Attachment {
        //            id          слот         zoom  spread recoil damage mag
        RED_DOT("red_dot", Slot.SIGHT, 1.35f, 1.0f, 1.0f, 1.0f, 0),
        SCOPE_X4("scope_x4", Slot.SIGHT, 4.0f, 1.0f, 1.0f, 1.0f, 0),
        EXT_MAG("ext_mag", Slot.MAG, 1.0f, 1.0f, 1.0f, 1.0f, 10),
        GRIP("grip", Slot.GRIP, 1.0f, 0.75f, 0.6f, 1.0f, 0),
        SUPPRESSOR("suppressor", Slot.MUZZLE, 1.0f, 0.9f, 1.0f, 0.9f, 0);

        final String id;
        final Slot slot;
        final float zoom, spread, recoil, damage;
        final int mag;

        Attachment(String id, Slot slot, float zoom, float spread, float recoil, float damage, int mag) {
            this.id = id;
            this.slot = slot;
            this.zoom = zoom;
            this.spread = spread;
            this.recoil = recoil;
            this.damage = damage;
            this.mag = mag;
        }

        @Nullable
        static Attachment byId(String id) {
            for (Attachment a : values()) if (a.id.equals(id)) return a;
            return null;
        }
    }

    static class AttachmentItem extends Item {
        final Attachment att;

        AttachmentItem(Attachment att) {
            super(new Item.Properties().tab(ItemGroup.TAB_COMBAT));
            this.att = att;
        }
    }

    // =====================================================================
    //  ЗБРОЯ (серверна логіка + встановлення деталей)
    // =====================================================================
    static class GunItem extends Item {
        static final float BASE_DAMAGE = 6f, BASE_SPREAD = 0.05f, BASE_RECOIL = 1.6f;
        static final int BASE_MAG = 12, DELAY = 4; // DELAY у тіках між пострілами

        GunItem(Properties p) {
            super(p);
        }

        // ---------- характеристики з урахуванням деталей (NBT) ----------
        static List<Attachment> installed(ItemStack s) {
            List<Attachment> list = new ArrayList<>();
            CompoundNBT t = s.getTag();
            if (t != null) {
                for (Slot sl : Slot.values()) {
                    Attachment a = Attachment.byId(t.getString(sl.key()));
                    if (a != null && a.slot == sl) list.add(a);
                }
            }
            return list;
        }

        @Nullable
        static Attachment sight(ItemStack s) {
            for (Attachment a : installed(s)) if (a.slot == Slot.SIGHT) return a;
            return null;
        }

        static float spread(ItemStack s) {
            float v = BASE_SPREAD;
            for (Attachment a : installed(s)) v *= a.spread;
            return v;
        }

        static float recoil(ItemStack s) {
            float v = BASE_RECOIL;
            for (Attachment a : installed(s)) v *= a.recoil;
            return v;
        }

        static float damage(ItemStack s) {
            float v = BASE_DAMAGE;
            for (Attachment a : installed(s)) v *= a.damage;
            return v;
        }

        static int magSize(ItemStack s) {
            int v = BASE_MAG;
            for (Attachment a : installed(s)) v += a.mag;
            return v;
        }

        static float zoom(ItemStack s) {
            Attachment a = sight(s);
            return a != null ? a.zoom : 1.15f; // 1.15 = цілик (залізні прицільні)
        }

        static int ammo(ItemStack s) {
            return s.hasTag() ? s.getTag().getInt("Ammo") : 0;
        }

        // ---------- ПКМ: встановити / зняти деталі ----------
        @Override
        public ActionResult<ItemStack> use(World w, PlayerEntity p, Hand h) {
            ItemStack gun = p.getItemInHand(h);
            ItemStack off = p.getOffhandItem();

            // Зброя в головній руці + деталь в лівій -> встановити
            if (h == Hand.MAIN_HAND && off.getItem() instanceof AttachmentItem) {
                if (!w.isClientSide) {
                    Attachment a = ((AttachmentItem) off.getItem()).att;
                    CompoundNBT t = gun.getOrCreateTag();
                    Attachment old = Attachment.byId(t.getString(a.slot.key()));
                    if (old != null) give(p, new ItemStack(ATT_ITEMS.get(old).get()));
                    t.putString(a.slot.key(), a.id);
                    off.shrink(1);
                    trimAmmo(p, gun);
                    w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ARMOR_EQUIP_IRON,
                            SoundCategory.PLAYERS, 1f, 1.2f);
                }
                return ActionResult.sidedSuccess(gun, w.isClientSide);
            }

            // Зброя в головній руці + гайковий ключ в лівій -> зняти все
            if (h == Hand.MAIN_HAND && off.getItem() == WRENCH.get()) {
                if (!w.isClientSide) {
                    CompoundNBT t = gun.getOrCreateTag();
                    for (Slot sl : Slot.values()) {
                        Attachment a = Attachment.byId(t.getString(sl.key()));
                        if (a != null) give(p, new ItemStack(ATT_ITEMS.get(a).get()));
                        t.remove(sl.key());
                    }
                    trimAmmo(p, gun);
                    w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ARMOR_EQUIP_IRON,
                            SoundCategory.PLAYERS, 1f, 0.8f);
                }
                return ActionResult.sidedSuccess(gun, w.isClientSide);
            }
            return ActionResult.pass(gun);
        }

        static void give(PlayerEntity p, ItemStack st) {
            if (!p.addItem(st)) p.drop(st, false);
        }

        // Якщо обойму зменшили (зняли збільшену) - зайві патрони повертаємо гравцю
        static void trimAmmo(PlayerEntity p, ItemStack gun) {
            CompoundNBT t = gun.getOrCreateTag();
            int extra = t.getInt("Ammo") - magSize(gun);
            if (extra > 0) {
                t.putInt("Ammo", t.getInt("Ammo") - extra);
                give(p, new ItemStack(AMMO.get(), extra));
            }
        }

        // Без цього предмет "підстрибує" щоразу, коли змінюється NBT (патрони)
        @Override
        public boolean shouldCauseReequipAnimation(ItemStack oldStack, ItemStack newStack, boolean slotChanged) {
            return slotChanged || oldStack.getItem() != newStack.getItem();
        }

        @Override
        public boolean shouldCauseBlockBreakReset(ItemStack oldStack, ItemStack newStack) {
            return oldStack.getItem() != newStack.getItem();
        }

        @Override
        @OnlyIn(Dist.CLIENT)
        public void appendHoverText(ItemStack s, @Nullable World w, List<ITextComponent> tip, ITooltipFlag f) {
            tip.add(new StringTextComponent("Патрони: " + ammo(s) + "/" + magSize(s)).withStyle(TextFormatting.GRAY));
            for (Attachment a : installed(s)) {
                tip.add(new TranslationTextComponent("item." + MODID + "." + a.id).withStyle(TextFormatting.DARK_AQUA));
            }
        }

        // ---------- пакети від клієнта ----------
        static void handle(ServerPlayerEntity p, int action) {
            ItemStack s = p.getMainHandItem();
            if (!(s.getItem() instanceof GunItem)) return;
            if (action == 2) reload(p, s);
            else shoot(p, s, action == 1);
        }

        static void reload(ServerPlayerEntity p, ItemStack s) {
            World w = p.level;
            CompoundNBT t = s.getOrCreateTag();
            long now = w.getGameTime();
            if (now < t.getLong("Next")) return;
            int ammo = t.getInt("Ammo"), need = magSize(s) - ammo, taken = 0;
            if (need <= 0) return;
            for (int i = 0; i < p.inventory.getContainerSize() && taken < need; i++) {
                ItemStack it = p.inventory.getItem(i);
                if (it.getItem() == AMMO.get()) {
                    int n = Math.min(need - taken, it.getCount());
                    it.shrink(n);
                    taken += n;
                }
            }
            if (taken > 0) {
                t.putInt("Ammo", ammo + taken);
                t.putLong("Next", now + 40); // ~2 секунди перезарядки
                w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.CROSSBOW_LOADING_END,
                        SoundCategory.PLAYERS, 1f, 0.8f);
            }
        }

        static void shoot(ServerPlayerEntity p, ItemStack s, boolean aiming) {
            World w = p.level;
            CompoundNBT t = s.getOrCreateTag();
            long now = w.getGameTime();
            if (now < t.getLong("Next")) return;

            if (t.getInt("Ammo") <= 0) { // порожньо: клац
                t.putLong("Next", now + 10);
                w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.DISPENSER_FAIL,
                        SoundCategory.PLAYERS, 0.6f, 1.8f);
                return;
            }
            t.putInt("Ammo", t.getInt("Ammo") - 1);
            t.putLong("Next", now + DELAY);

            boolean silent = installed(s).contains(Attachment.SUPPRESSOR);
            w.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.DISPENSER_LAUNCH,
                    SoundCategory.PLAYERS, silent ? 0.3f : 2.0f, 2.0f);

            // Розкид: з прицілу в 4 рази менший, на бігу удвічі більший
            float spread = spread(s) * (aiming ? 0.25f : 1f) * (p.isSprinting() ? 2f : 1f);
            Random r = w.random;
            Vector3d eye = p.getEyePosition(1f);
            Vector3d dir = p.getLookAngle().add(
                    r.nextGaussian() * spread, r.nextGaussian() * spread, r.nextGaussian() * spread).normalize();
            Vector3d end = eye.add(dir.scale(80));

            BlockRayTraceResult br = w.clip(new RayTraceContext(eye, end,
                    RayTraceContext.BlockMode.COLLIDER, RayTraceContext.FluidMode.NONE, p));
            Vector3d to = br.getType() == RayTraceResult.Type.MISS ? end : br.getLocation();
            AxisAlignedBB box = p.getBoundingBox().expandTowards(to.subtract(eye)).inflate(1.0);
            EntityRayTraceResult er = ProjectileHelper.getEntityHitResult(
                    w, p, eye, to, box, e -> !e.isSpectator() && e.isPickable());

            if (er != null) {
                Entity target = er.getEntity();
                float dmg = damage(s);
                if (er.getLocation().y > target.getY() + target.getBbHeight() * 0.8) dmg *= 2f; // хедшот
                target.invulnerableTime = 0; // щоб швидка стрільба не "ковталась" кадрами імунітету
                target.hurt(DamageSource.playerAttack(p), dmg);
            }
        }
    }

    // =====================================================================
    //  КЛІЄНТ: рендер зброї з деталями (ISTER)
    // =====================================================================
    @OnlyIn(Dist.CLIENT)
    static class GunRenderer extends ItemStackTileEntityRenderer {
        @Override
        public void renderByItem(ItemStack s, ItemCameraTransforms.TransformType type, MatrixStack ms,
                                 IRenderTypeBuffer buf, int light, int overlay) {
            IVertexBuilder vb = buf.getBuffer(RenderTypeLookup.getRenderType(s, true));
            boolean sight = false, mag = false;

            part("gun_base", s, ms, vb, light, overlay);
            for (Attachment a : GunItem.installed(s)) {
                part("part_" + a.id, s, ms, vb, light, overlay);
                sight |= a.slot == Slot.SIGHT;
                mag |= a.slot == Slot.MAG;
            }
            if (!sight) part("part_iron", s, ms, vb, light, overlay); // залізні приціли, якщо оптики нема
            if (!mag) part("part_mag", s, ms, vb, light, overlay);    // стандартна обойма
        }

        private static void part(String name, ItemStack s, MatrixStack ms, IVertexBuilder vb, int light, int overlay) {
            Minecraft mc = Minecraft.getInstance();
            IBakedModel m = mc.getModelManager().getModel(new ResourceLocation(MODID, "item/" + name));
            mc.getItemRenderer().renderItem(s, ItemCameraTransforms.TransformType.NONE, light, overlay, ms, vb);
        }
    }

    // =====================================================================
    //  КЛІЄНТ: реєстрація (шина мода)
    // =====================================================================
    @Mod.EventBusSubscriber(modid = MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class ClientModEvents {
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent e) {
            ClientRegistry.registerKeyBinding(ClientEvents.RELOAD);
        }

        @SubscribeEvent
        public static void models(ModelRegistryEvent e) {
            for (String n : new String[]{"gun_base", "part_iron", "part_mag"}) {
                ModelLoader.addSpecialModel(new ResourceLocation(MODID, "item/" + n));
            }
            for (Attachment a : Attachment.values()) {
                ModelLoader.addSpecialModel(new ResourceLocation(MODID, "item/part_" + a.id));
            }
        }
    }

    // =====================================================================
    //  КЛІЄНТ: приціл (ADS), стрільба, віддача, HUD
    // =====================================================================
    @Mod.EventBusSubscriber(modid = MODID, value = Dist.CLIENT)
    public static class ClientEvents {
        public static final KeyBinding RELOAD =
                new KeyBinding("key.zapoc.reload", GLFW.GLFW_KEY_R, "key.categories.zapoc");
        static final ResourceLocation SCOPE = new ResourceLocation(MODID, "textures/gui/scope.png");

        // Куди зсунути зброю, щоб приціл опинився по центру екрана.
        // Якщо приціл трохи "не в центрі" - підкрути ці три числа.
        static final double ADS_X = -0.56, ADS_Y = 0.18, ADS_Z = 0.0;

        static float aim, aimPrev; // 0 = від стегна, 1 = повністю в прицілі
        static int lastShot;

        static float ease(float t) {
            return t * t * (3f - 2f * t);
        }

        @SubscribeEvent
        public static void tick(TickEvent.ClientTickEvent e) {
            if (e.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();
            ClientPlayerEntity p = mc.player;
            boolean reload = RELOAD.consumeClick();

            aimPrev = aim;
            boolean holding = p != null && mc.screen == null && p.getMainHandItem().getItem() instanceof GunItem;
            boolean aiming = holding && mc.options.keyUse.isDown();
            aim = MathHelper.clamp(aim + (aiming ? 0.25f : -0.25f), 0f, 1f);
            if (!holding) return;

            ItemStack s = p.getMainHandItem();
            if (reload) NET.sendToServer(new Msg(2));

            // ЛКМ (можна тримати) = стрільба
            if (mc.options.keyAttack.isDown() && p.tickCount - lastShot >= GunItem.DELAY && GunItem.ammo(s) > 0) {
                lastShot = p.tickCount;
                NET.sendToServer(new Msg(aiming ? 1 : 0));
                float r = GunItem.recoil(s) * (aiming ? 0.6f : 1f);
                p.xRot = Math.max(-90f, p.xRot - r);
                p.yRot += (p.level.random.nextFloat() - 0.5f) * r * 0.6f;
                p.xRotO = p.xRot;
                p.yRotO = p.yRot;
            }
        }

        // ЛКМ зі зброєю не б'є і не ламає
        @SubscribeEvent
        public static void click(InputEvent.ClickInputEvent e) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && e.isAttack() && mc.player.getMainHandItem().getItem() instanceof GunItem) {
                e.setCanceled(true);
                e.setSwingHand(false);
            }
        }

        // У прицілі рухаємось повільніше (і не бігаємо)
        @SubscribeEvent
        public static void input(InputUpdateEvent e) {
            if (aim > 0.5f) {
                e.getMovementInput().leftImpulse *= 0.45f;
                e.getMovementInput().forwardImpulse *= 0.45f;
            }
        }

        // Збільшення (зум) прицілу
        @SubscribeEvent
        public static void fov(FOVUpdateEvent e) {
            ItemStack s = e.getEntity().getMainHandItem();
            if (aim <= 0f || !(s.getItem() instanceof GunItem)) return;
            float zoom = 1f + (GunItem.zoom(s) - 1f) * ease(aim);
            e.setNewfov(e.getNewfov() / zoom);
        }

        // Зброя їде в центр екрана
        @SubscribeEvent
        public static void hand(RenderHandEvent e) {
            if (e.getHand() != Hand.MAIN_HAND || !(e.getItemStack().getItem() instanceof GunItem)) return;
            float t = ease(MathHelper.lerp(e.getPartialTicks(), aimPrev, aim));
            if (t <= 0f) return;
            e.getMatrixStack().translate(ADS_X * t, ADS_Y * t, ADS_Z * t);
        }

        // Приціл/точка замість стандартного перехрестя + лічильник патронів
        @SubscribeEvent
        public static void overlayPre(RenderGameOverlayEvent.Pre e) {
            Minecraft mc = Minecraft.getInstance();
            if (e.getType() != RenderGameOverlayEvent.ElementType.CROSSHAIRS || mc.player == null) return;
            ItemStack s = mc.player.getMainHandItem();
            if (!(s.getItem() instanceof GunItem)) return;
            e.setCanceled(true);

            MatrixStack ms = e.getMatrixStack();
            int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
            int cx = w / 2, cy = h / 2;
            Attachment sight = GunItem.sight(s);

            if (aim > 0.85f && sight == Attachment.SCOPE_X4) {
                // чорна маска з круглим вікном + перехрестя
                mc.getTextureManager().bind(SCOPE);
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.color4f(1f, 1f, 1f, 1f);
                int x = (w - h) / 2;
                AbstractGui.blit(ms, x, 0, h, h, 0, 0, 256, 256, 256, 256);
                AbstractGui.fill(ms, 0, 0, x, h, 0xFF000000);
                AbstractGui.fill(ms, x + h, 0, w, h, 0xFF000000);
                RenderSystem.disableBlend();
            } else if (aim > 0.85f && sight == Attachment.RED_DOT) {
                AbstractGui.fill(ms, cx - 1, cy - 1, cx + 2, cy + 2, 0xFFFF2020); // червона точка
            } else if (aim < 0.3f) {
                AbstractGui.fill(ms, cx - 1, cy - 1, cx + 1, cy + 1, 0xCCFFFFFF); // маленька точка "від стегна"
            }
        }

        @SubscribeEvent
        public static void overlayPost(RenderGameOverlayEvent.Post e) {
            Minecraft mc = Minecraft.getInstance();
            if (e.getType() != RenderGameOverlayEvent.ElementType.ALL || mc.player == null || mc.options.hideGui) return;
            ItemStack s = mc.player.getMainHandItem();
            if (!(s.getItem() instanceof GunItem)) return;

            int reserve = 0;
            for (ItemStack it : mc.player.inventory.items) if (it.getItem() == AMMO.get()) reserve += it.getCount();
            String txt = GunItem.ammo(s) + " / " + reserve;
            int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
            mc.font.drawShadow(e.getMatrixStack(), txt, w - 12 - mc.font.width(txt), h - 36, 0xFFFFFF);
        }
    }
}
