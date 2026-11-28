/**
 * 极简 canvas 曲线绘制（无图表库）：60s 统计样本 → 折线 + 渐变填充（F-PLAY-03）。
 */

export interface CurveOptions {
  color: string
  fillTop: string
  /** 曲线最大值的下限（如档位 fps），避免曲线顶格 */
  minMax?: number
}

/** 把最大值归整到 1/2/5×10^n 的"好数"，坐标刻度更自然 */
export function niceMax(v: number): number {
  if (!Number.isFinite(v) || v <= 0) return 1
  const p = 10 ** Math.floor(Math.log10(v))
  const m = v / p
  const nice = m <= 1 ? 1 : m <= 2 ? 2 : m <= 5 ? 5 : 10
  return nice * p
}

export function drawCurve(canvas: HTMLCanvasElement | null, samples: number[], opts: CurveOptions): void {
  if (!canvas) return
  const ctx = canvas.getContext('2d')
  if (!ctx) return

  const dpr = window.devicePixelRatio || 1
  const w = Math.max(80, canvas.clientWidth)
  const h = Math.max(36, canvas.clientHeight)
  if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
    canvas.width = Math.round(w * dpr)
    canvas.height = Math.round(h * dpr)
  }
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  ctx.clearRect(0, 0, w, h)

  // 背景网格（3 条横线）
  ctx.strokeStyle = 'rgba(255,255,255,0.07)'
  ctx.lineWidth = 1
  for (let i = 1; i <= 3; i++) {
    const y = (h / 4) * i
    ctx.beginPath()
    ctx.moveTo(0, y)
    ctx.lineTo(w, y)
    ctx.stroke()
  }

  if (samples.length === 0) return

  const max = niceMax(Math.max(...samples, opts.minMax ?? 0))
  const stepX = samples.length > 1 ? w / (samples.length - 1) : w
  const pt = (v: number, i: number): [number, number] => [i * stepX, h - 2 - (Math.max(0, v) / max) * (h - 6)]

  // 渐变填充
  ctx.beginPath()
  ctx.moveTo(0, h)
  samples.forEach((v, i) => {
    const [x, y] = pt(v, i)
    ctx.lineTo(x, y)
  })
  ctx.lineTo(w, h)
  ctx.closePath()
  const grad = ctx.createLinearGradient(0, 0, 0, h)
  grad.addColorStop(0, opts.fillTop)
  grad.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = grad
  ctx.fill()

  // 折线
  ctx.beginPath()
  samples.forEach((v, i) => {
    const [x, y] = pt(v, i)
    if (i === 0) ctx.moveTo(x, y)
    else ctx.lineTo(x, y)
  })
  ctx.strokeStyle = opts.color
  ctx.lineWidth = 1.6
  ctx.stroke()
}
