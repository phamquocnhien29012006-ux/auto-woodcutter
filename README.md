# Auto Woodcutter Addon (Meteor 1.21.11)

Module **`auto-woodcutter`** xuất hiện trong tab **Misc** của Meteor Client 1.21.11.

## Tính năng
- **Tự động chặt gỗ:** Tìm kiếm các khối gỗ (`BlockTags.LOGS`) trong bán kính cài đặt, tự chuyển sang rìu trên hotbar, tự đi tới cây và chặt.
- **Né người chơi (Player Avoidance):**
  - `Flee`: Dừng chặt và chạy ngược hướng ra xa người chơi lạ cho đến khi an toàn.
  - `PauseAndSneak`: Dừng chặt và cúi người (Shift) khi có người lại gần.
  - `Disconnect`: Tự thoát server ngay lập tức khi có người lại gần.
  - Hỗ trợ `Ignore Friends` để không né bạn bè đã thêm trong Meteor.

## Cách đóng gói thành file `.jar` (miễn phí trên GitHub)
1. Tạo một repository mới trên GitHub và tải toàn bộ thư mục này lên (hoặc dùng [Meteor Addon Template](https://github.com/MeteorDevelopment/meteor-addon-template) rồi chép đè thư mục `src/` vào).
2. Vào tab **Actions** trên GitHub và chạy workflow **Build Meteor Addon**.
3. Tải file `.jar` trong mục **Artifacts** về và thả vào `.minecraft/mods/` cùng với `meteor-client-1.21.11.jar`.
