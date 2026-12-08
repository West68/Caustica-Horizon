package dev.comfyfluffy.caustica.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanGpuTextureView;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.rt.RtContext;
import dev.comfyfluffy.caustica.rt.entity.RtEntityTextures;
import java.lang.reflect.*;

/** Reuses DH's own color-ratio block atlas. No duplicate images or full-screen pass. */
public final class DhLodTextures {
 private static Object atlas;private static Method upload,wrapper,view,handlerUpload;private static java.util.Map<?,?> handlers;
 private static boolean unavailable;private static long lastView;private static int slot;
 public static int slot(){return slot;}
 public static void prepare(RtContext ctx) {
  slot=0;if(unavailable)return;
  try {
   if(atlas==null){var c=Class.forName("com.seibel.distanthorizons.common.render.blaze.wrappers.texture.BlazeBlockTextureAtlas");Object a=c.getField("INSTANCE").get(null);
    try{upload=c.getMethod("uploadPendingTiles");}
    catch(NoSuchMethodException dh34){
     // DH 3.4 moved the upload into one handler per render definition, kept by LodRenderer.
     upload=null;Field f=Class.forName("com.seibel.distanthorizons.core.render.renderer.LodRenderer").getDeclaredField("TEXTURE_UPLOAD_HANDLER_BY_RENDER_DEF");f.setAccessible(true);handlers=(java.util.Map<?,?>)f.get(null);
     handlerUpload=Class.forName("com.seibel.distanthorizons.core.render.DhBlockTextureAtlasUploadHandler").getMethod("uploadPendingTiles");}
    wrapper=c.getMethod("getTextureWrapper");view=wrapper.getReturnType().getMethod("getTextureView");atlas=a;}
   // The skipped DH draw normally does this upload. Run it before Caustica begins its RT commands.
   if(upload!=null)upload.invoke(atlas);
   else for(Object h:handlers.values().toArray())if(h!=null)handlerUpload.invoke(h); // DH creates its handler on its first LOD pass
   Object w=wrapper.invoke(atlas);if(w==null)return;
   Object result=view.invoke(w);if(!(result instanceof GpuTextureView any)||any.isClosed())return;
   long handle=any instanceof VulkanGpuTextureView v?v.vkImageView():dev.comfyfluffy.caustica.rt.host.RtHosts.imageView(any);
   if(handle==0L)return;
   if(lastView!=0 && lastView!=handle){RenderSystem.getDevice().createCommandEncoder().submit();ctx.waitIdle();}
   slot=RtEntityTextures.INSTANCE.externalSlot("dh.block-ratios",handle);lastView=handle;
  }catch(ReflectiveOperationException|LinkageError e){unavailable=true;CausticaMod.LOGGER.warn("DH optional block-ratio atlas unavailable; retaining flat LOD materials",e);}
 }
 private DhLodTextures(){}
}
