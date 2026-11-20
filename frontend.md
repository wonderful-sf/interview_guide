---
paths:
  - "frontend/src/**/*.ts"
  - "frontend/src/**/*.tsx"
  - "frontend/src/**/*.css"
  - "frontend/package.json"
  - "frontend/vite.config.ts"
---

# Frontend Rules

## Structure

- 页面组件放在 `frontend/src/pages/`。
- 可复用组件放在 `frontend/src/components/`。
- API 客户端放在 `frontend/src/api/`，复用 `request.ts`。
- 共享类型放在 `frontend/src/types/`。
- 路由路径放在 `frontend/src/constants/routes.ts`。

## API

- 后端接口返回 `Result<T>` 结构，前端 API 层负责解包和错误处理。
- 不要在页面组件里直接拼接重复的 Axios 配置。
- Provider、知识库、面试、简历等模块沿用现有 API 文件拆分。

## UI

- 延续现有 React + TailwindCSS 4 风格，不引入新的 UI 框架。
- 操作按钮优先使用 `lucide-react` 图标加清晰文本或 tooltip。
- 表单状态要包含 loading、success、error 和 disabled 处理。
- 不要把业务说明性长文塞进页面；优先让界面直接可操作。

## Fluid Layout and Responsive Sizing

- 所有页面和共享组件采用流式布局与响应式设计，尺寸随父容器和视口调整。
- 布局优先使用 Flexbox、CSS Grid、`minmax()`、`fr`、`%`、`clamp()`、`aspect-ratio`；内容区使用 `w-full` 配合合理的 `max-width` 约束。
- 组件宽高、最小/最大宽高、间距和字号使用 Tailwind 相对尺寸或 `rem`。视口相关的空间约束可使用 `vw`、`vh`、`dvh` 和 `clamp()`，字体保持相对单位，不跟随视口宽度缩放。
- 业务 UI 源码不得用 `px` 硬编码盒模型宽高、最小/最大宽高、间距或字号。避免固定 `min-width`；Flex/Grid 子项使用 `min-w-0`、`minmax(0, 1fr)`、换行或响应式断点防止溢出。
- 固定比例媒体优先使用 `aspect-ratio`。图表、对话框、侧栏、工具栏等组件应设定弹性约束和窄屏布局，不能依赖桌面固定尺寸。
- 新增或重构页面至少检查 320、390、768、1024、1440 CSS 像素视口，确认无横向滚动、遮挡、内容裁切和交互目标重叠。

## Verification

- 前端改动后运行 `cd frontend && pnpm run build`。
- 涉及浏览器交互时，用本地浏览器实际打开页面验证。
