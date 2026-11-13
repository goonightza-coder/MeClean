# MeClean

แอป Android ลบรูปซ้ำ (Kotlin + Jetpack Compose) ทำงานในเครื่อง ไม่อัปโหลดรูป

- หาซ้ำเป๊ะ (hash), ภาพคล้าย (dHash/pHash + BK-tree + SSIM), ภาพเบลอ/มืด, โหมด AI (MobileNetV3 TFLite, ปิดได้)
- ย้ายเข้าถังขยะของแอป (เก็บ 30 วัน) พร้อมเลิกทำ
- Build ผ่าน GitHub Actions (`.github/workflows/build.yml`)
- โค้ดเก่าของ CarMP3 เก็บไว้ที่ `old-carmp3/`
