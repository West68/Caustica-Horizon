package dev.comfyfluffy.caustica.rt;
import dev.comfyfluffy.caustica.rt.entity.LightOwnerMask;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class LightOwnerMaskTest {
 @Test void ownerMetadataReusesReservedTableLaneWithoutGrowingPayload() throws Exception {
  String source=java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/dev/comfyfluffy/caustica/rt/entity/RtEntities.java"));
  String hit=java.nio.file.Files.readString(java.nio.file.Path.of("shaders/world/world.rchit.slang"));
  String ray=java.nio.file.Files.readString(java.nio.file.Path.of("shaders/world/world.rgen.slang"));
  assertTrue(source.contains("entity == mc.player"));
  assertTrue(source.contains("entry + 56, LightOwnerMask.owner(mask) ? 1 : 0"));
  assertTrue(ray.contains("FRAME_FLAG_HELD_SELF_SHADOW)!=0u?HELD_SELF_SHADOW_CLEARANCE:.002"));
  assertTrue(hit.contains("if(g.reserved.x!=0u) payload.flags |= PAYLOAD_HELD_OWNER"));
  assertTrue(ray.contains("if((payload.flags & PAYLOAD_HELD_OWNER)!=0u && !(heldSelfVertex && firstPersonReceiver))return"));
 }
 @Test void ownerRetainsCameraAndGeneralShadowsButNotOwnLampShadow(){
  int mask=LightOwnerMask.receiver(255,true);
  assertEquals(3,mask&3);assertEquals(0,mask&4);
  assertEquals(1,LightOwnerMask.receiver(1,true));
  assertEquals(5,LightOwnerMask.receiver(1,false));
  assertEquals(255,LightOwnerMask.receiver(255,false));
  // 旧行为：两参数版本等同于自身阴影关闭，主人标记由缺 HELD_SHADOW 表示
  assertEquals(LightOwnerMask.receiver(255,true),LightOwnerMask.receiver(255,true,false));
  assertTrue(LightOwnerMask.owner(LightOwnerMask.receiver(255,true)));
  assertFalse(LightOwnerMask.owner(LightOwnerMask.receiver(255,false)));
  assertFalse(LightOwnerMask.owner(LightOwnerMask.receiver(255,false,true)));
 }
 @Test void selfShadowKeepsOwnerTagButJoinsHeldShadowRays(){
  int body=LightOwnerMask.receiver(255,true,true);
  assertEquals(4,body&4);            // 参与手持光阴影射线
  assertTrue(LightOwnerMask.owner(body)); // 仍不被自己的灯照亮
  assertEquals(255,body&0xFF);        // TLAS 8 位掩码不变
  int firstPerson=LightOwnerMask.receiver(1,true,true);
  assertEquals(5,firstPerson&0xFF);
  assertTrue(LightOwnerMask.owner(firstPerson));
  assertEquals(255,new dev.comfyfluffy.caustica.rt.accel.RtAccel.Instance(new float[12],0L,0,body).mask());
 }
}
