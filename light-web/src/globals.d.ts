declare module "*.frag" { const source: string; export default source; }
declare module "*.vert" { const source: string; export default source; }
declare module "*/build/decoder.js" { const create: (o: object) => Promise<unknown>; export default create; }
declare const VERSION: string;
