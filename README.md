# Advanced Hitbox Framework (AHF)

Posed per-limb OBB rig + hit-part classification (`HitboxPart`) for humanoid `LivingEntity` targets.

| Minecraft | Loader | Project | Status |
|---[AhfConfig.java](common/src/main/java/com/wf/ahf/config/AhfConfig.java)
[AhfConfigSpec.java](versions/1.20.1/src/main/java/com/wf/ahf/config/AhfConfigSpec.java)
[AhfConfigSpec.java](versions/1.21.1/src/main/java/com/wf/ahf/config/AhfConfigSpec.java)
[AhfConfigSpec.java](versions/26.1/src/main/java/com/wf/ahf/config/AhfConfigSpec.java)
[AhfForge.java](versions/1.20.1/src/main/java/com/wf/ahf/AhfForge.java)
[AhfNeoForge.java](versions/1.21.1/src/main/java/com/wf/ahf/AhfNeoForge.java)
[AhfNeoForge.java](versions/26.1/src/main/java/com/wf/ahf/AhfNeoForge.java)
[AhfNetwork.java](versions/1.20.1/src/main/java/com/wf/ahf/network/AhfNetwork.java)
[AhfNetwork.java](versions/1.21.1/src/main/java/com/wf/ahf/network/AhfNetwork.java)
[AhfNetwork.java](versions/26.1/src/main/java/com/wf/ahf/network/AhfNetwork.java)
[AhfServerEvents.java](versions/1.20.1/src/main/java/com/wf/ahf/AhfServerEvents.java)
[AhfServerEvents.java](versions/1.21.1/src/main/java/com/wf/ahf/AhfServerEvents.java)
[AhfServerEvents.java](versions/26.1/src/main/java/com/wf/ahf/AhfServerEvents.java)
[ArmSolver.java](versions/1.20.1/src/main/java/com/wf/ahf/rig/ArmSolver.java)
[ArmSolver.java](versions/1.21.1/src/main/java/com/wf/ahf/rig/ArmSolver.java)
[ArmSolver.java](versions/26.1/src/main/java/com/wf/ahf/rig/ArmSolver.java)
[GunPoses.java](versions/1.20.1/src/main/java/com/wf/ahf/pose/GunPoses.java)
[GunPoses.java](versions/1.21.1/src/main/java/com/wf/ahf/pose/GunPoses.java)
[GunPoses.java](versions/26.1/src/main/java/com/wf/ahf/pose/GunPoses.java)
[HumanoidRig.java](versions/1.20.1/src/main/java/com/wf/ahf/rig/HumanoidRig.java)
[HumanoidRig.java](versions/1.21.1/src/main/java/com/wf/ahf/rig/HumanoidRig.java)
[HumanoidRig.java](versions/26.1/src/main/java/com/wf/ahf/rig/HumanoidRig.java)
[PoseClip.java](common/src/main/java/com/wf/ahf/pose/PoseClip.java)
[RenderPose.java](versions/1.20.1/src/main/java/com/wf/ahf/client/pose/RenderPose.java)
[RenderPose.java](versions/1.21.1/src/main/java/com/wf/ahf/client/pose/RenderPose.java)
[RenderPose.java](versions/26.1/src/main/java/com/wf/ahf/client/pose/RenderPose.java)
[stance.glb](common/src/main/resources/assets/ahf/animations/stance.glb)
[StanceClips.java](common/src/main/java/com/wf/ahf/stance/StanceClips.java)
[StancePose.java](versions/1.20.1/src/main/java/com/wf/ahf/stance/StancePose.java)
[StancePose.java](versions/1.21.1/src/main/java/com/wf/ahf/stance/StancePose.java)
[StancePose.java](versions/26.1/src/main/java/com/wf/ahf/stance/StancePose.java)|---|---|---|
| 1.21.1 | NeoForge | `:1.21.1` | maintained (reference) |
| 1.20.1 | Forge | `:1.20.1` | parity; TACZ hooks wired |
| 26.1 | NeoForge | `:26.1` | parity minus PlayerAnimator compat (no 26.x build) |

`:common` = pure Java, compiled into each version jar.

## Entry points (all versions)
- `HitboxApi.classifyRay` / `classifyRayPierced(victim, from, to)` -> `RayHit(part, t, limb)` / entry-ordered list. Segment-limited. Rig limb box first; else nearest part to the registration-box entry (`limb` false; PRECISE: only within `hitGapRejectTolerance` of a limb box).
- `HitboxApi.classifyHit` / `classifyHitPierced(victim, src, cat)`, `HitSampler.pick` (weighted fallback), `shouldRejectGap`. Source implementing `AhfHitSource` (segment, tick, optional part) => classified + gap-tested on that segment at that tick; part given => never a gap.
- `HitRegistration.registrationBox(entity[, box])`; applied to vanilla `ProjectileUtil.getEntityHitResult` (both overloads; eye-inside test keeps the vanilla box).
- Lag comp: `EntityHistory.snapshot` / `bounds` / `has` / `candidates(level, gameTime, from, to[, pad <= MAX_CANDIDATE_PAD], out)` / `segmentHits(box, pad, from, to)` / `broadcastTick`; `HitboxApi.classifyRay[Pierced](victim, from, to, gameTime | Snapshot)`, `rayHitsWithin(victim, from, to, gameTime, pad)`; `RttProbe.rttNanos` / `maxRewindTicks` / `boundViewTick(player, viewTick, now)`.
- Stance (server): `AhfStance.request(player, StanceRequest)`, `setDowned`, `setCrawl`, `weaponsBlocked`, `posture`, `get` (state view), `getOrCreate`, `eyeOffset`, `addRule(StanceRule)` (runs on owner + server). Owner: `StanceClient.request`.
- `AhfStances.register(Stance)`; `HumanoidRig.setAnimSampler` (PlayerAnimator compat, registered client-side when `playeranimator` is loaded); stance + pose-set render = `RenderPose`, no dependency.
- `AhfHooks` (any-of / priority, never replace): `addHeldGun`, `addEnvelopeTarget` (players always targets), `addGunAimProgress(priority, fn)` (NaN = no opinion; all NaN => 0), `addHandTargets` (wrist targets per rig tick => arms solved by `ArmSolver`, the solve a drawn-arm IK should share), `addPoseSet(fn)`, `addItemOffset(fn)` (blocks, added to `right_item` / `left_item` while a set poses the entity), `addRigPose` (whole-body owner, e.g. physics), `addFooting` (1.21.1: soles + lean, the rest of the pose kept).
- Jointed body (client): `BodyRenderer` draws players as `assets/ahf/models/player_{wide,slim}.glb` with bends (waist, elbows, knees); `AhfBody.overrideArm` for consumer arm IK; `BodyRenderer.skin` = joint matrices, `BodyRenderer.bends` = posed waist / elbow / knee bends of a model.
- Pose library: `PoseLibrary.register(id, glb)` (AHF animation GLB, docs/DESIGN.md "Animation files"; Bedrock/GeckoLib JSON: `tools/bedrock2glb`); `AhfHooks.addPoseSet(fn)` names a gun holder's set; `GunPoses.select` = shared clip choice (rig + `RenderPose`); `GunPoses.playOnce(entity, FIRE | RELOAD)` starts a one-shot on either side (separate client / server state). `HumanoidRig.computeServer` = rig without the client animation sampler.
- Posture transitions: `transitions.glb` (`<from>_to_<to>`) played absolute over the posture blend, eased in / out (`StancePose.TRANSITION_EASE`).
- Floor contact: any stance pose => body dropped onto the floor (lowest head / torso / leg point of the rig, `HumanoidRig.floor`); render and rig alike; blend / queued / PRONE + held item below it (`AhfHooks.addHeldOutline`, 1.21.1) => arms pitched up onto it (`HumanoidRig.heldLow`). Stance syncs flush with the pose change (vanilla entity data otherwise leads by a tick).
- Eye (`getEyePosition`, camera; `getEyeY` untouched): stance pose or unridden gun hold => drawn neck height (`HumanoidRig.eye`) + lean x; x/z never follow a lying head. Box eye != drawn eye under gun holds (hold_lower knees: head -0.05..0.10).

## Config
- `config/ahf-common.toml` (`AhfConfigSpec`) -> `AhfConfig`; setters package-private. Reload re-binds, reloads `config/ahf_hitbox_rig.json`, re-sends hit authority.
- Client pose stream on iff `hitAuthority = CLIENT_HINT || animatedHitboxes` (server-sent at login).

## Build
Launcher JVM >= 21 (Prism 0.5.17); `gradle/gradle-daemon-jvm.properties` selects a local JDK 21 when `JAVA_HOME` is older. Gradle 9.4.0: Prism's fabric-loom 1.16.1 needs plugin API 9.4; 9.2.0 fails to resolve.

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
./gradlew :1.21.1:build                # jar + JUnit (src/test); same for :1.20.1, :26.1
./gradlew :1.21.1:runGameTestServer    # src/gametest; not in the jar; same for :1.20.1, :26.1
```

## Credits
Rig extracted from WFMedical.
