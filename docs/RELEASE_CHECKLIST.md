# Coco Pocket AI Release Checklist

## Source and reproducibility
- [ ] Git tree status reviewed; release commit identified.
- [ ] Build uses Gradle wrapper and pinned compatible dependencies.
- [ ] Native llama.cpp commit and build flags recorded.
- [ ] Model weights are not bundled in APK.
- [ ] Debug symbols / keep rules / JNI obfuscation reviewed.
- [ ] License notices for app dependencies and model metadata included.

## Functionality
- [ ] Local chat works in strict offline mode.
- [ ] Model import, validation, load, switch and removal work.
- [ ] Memory persists across force-stop/restart and model switch.
- [ ] Project isolation tests pass.
- [ ] Document citations/provenance work.
- [ ] Agent tools enforce risk tiers and approvals.
- [ ] Task recovery does not duplicate side effects.

## Security and privacy
- [ ] No analytics, ads, cloud inference or hidden telemetry dependencies.
- [ ] Network audit recorded; only explicit model acquisition can make outbound requests.
- [ ] Database encryption verified.
- [ ] Android backup policy verified.
- [ ] Prompt-injection and memory-poisoning tests pass.
- [ ] No unrestricted shell/filesystem execution exposed to model.

## Physical device
- [ ] Tested on Nothing Phone (2a) Plus.
- [ ] Actual Android version/API recorded.
- [ ] ARM64 native libraries load.
- [ ] Model load, TTFT, prompt processing and decode speed recorded.
- [ ] Peak RSS/KV cache/temperature/battery measured.
- [ ] Low-memory and thermal recovery tested.
- [ ] Edge-to-edge, keyboard and rotation tested.

## Packaging
- [ ] APK installs and launches.
- [ ] Launcher icon and monochrome layer render correctly.
- [ ] APK does not contain PDFs, design screenshots, model weights or desktop-only resources.
- [ ] APK version and SHA-256 recorded.
- [ ] User documentation and known limitations updated.
- [ ] Production signing/publishing received owner approval.

A release with missing physical-device checks must be labelled NOT DEVICE-VERIFIED.
