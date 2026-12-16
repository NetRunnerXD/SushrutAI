// Minimal typings for the vendored three.js r170 build (lib/landing/three.module.js), used by the /landing hero sphere.
export const AdditiveBlending: number;
export const NormalBlending: number;
export class BufferAttribute { constructor(array: ArrayLike<number>, itemSize: number); }
export class BufferGeometry { setAttribute(name: string, attribute: BufferAttribute): this; dispose(): void; }
export class PerspectiveCamera { constructor(fov?: number, aspect?: number, near?: number, far?: number); }
export class Scene { add(...objects: unknown[]): this; }
export class Points { constructor(geometry?: BufferGeometry, material?: ShaderMaterial); }
export class ShaderMaterial {
  constructor(parameters?: Record<string, unknown>);
  uniforms: Record<string, { value: number }>;
  blending: number;
  needsUpdate: boolean;
  dispose(): void;
}
export class WebGLRenderer {
  constructor(parameters?: { canvas?: HTMLCanvasElement; alpha?: boolean; antialias?: boolean; premultipliedAlpha?: boolean });
  setClearColor(color: number, alpha?: number): void;
  setSize(width: number, height: number, updateStyle?: boolean): void;
  render(scene: Scene, camera: PerspectiveCamera): void;
  dispose(): void;
  forceContextLoss(): void;
}
