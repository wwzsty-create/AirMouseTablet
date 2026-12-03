# AirMouseTablet（Android 14 后置摄像头手追鼠标）

基于 **CameraX（后置摄像头）+ MediaPipe Hand Landmarker + 无障碍服务（AccessibilityService）+ 悬浮窗光标** 的平板隔空手追鼠标项目。

## 1. 编译前准备（重要）

1. 下载 MediaPipe 手部关键点模型文件（约 7.5 MB）：
   https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task
2. 将下载的 `hand_landmarker.task` 放入项目的 `app/src/main/assets/` 目录中（完整路径：`app/src/main/assets/hand_landmarker.task`）。
3. 使用 **Android Studio** 打开本项目目录，等待 Gradle Sync 完成，连接 Android 14 平板并点击 Run。

## 2. 手势映射

| 功能 | 手势动作 | 光标状态颜色 |
| --- | --- | --- |
| 移动光标 | 伸出食指移动 | 蓝色 |
| 点击左键 | 拇指 + 食指轻捏后迅速松开（< 230ms） | 浅蓝色 |
| 按住拖动 | 拇指 + 食指捏住不放并移动，松开结束 | 橙色 |
| 点击右键 | 拇指 + 中指捏合（触发 650ms 长按菜单） | 紫色 |
| 点击返回 | 拇指 + 无名指捏合（触发系统返回键） | 绿色 |

## 3. 平板端使用步骤

1. 打开 App，依次授权 **摄像头与通知权限**、**悬浮窗权限**、**无障碍服务（后置手追鼠标控制服务）**。
2. 根据平板摆放方式，在界面中按需开启 **水平镜像 X 轴** 或 **垂直翻转 Y 轴**。
3. 点击 **启动后置手追鼠标**，即可切换到其他 App 使用隔空光标控制。
