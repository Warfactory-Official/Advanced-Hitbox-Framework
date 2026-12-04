Bedrock / GeckoLib player-animation JSON -> AHF animation GLB (`docs/DESIGN.md` "Animation files").

```
G=<gson.jar>
javac -cp $G -d out Bedrock2Glb.java BedrockClip.java
java -cp $G:out Bedrock2Glb in.json out.glb [golden.json]
```

`BedrockClip` = PlayerAnimator 2.0.4 evaluator (legacy; bitwise); `golden.json` = its values for `PoseClipTest`.
