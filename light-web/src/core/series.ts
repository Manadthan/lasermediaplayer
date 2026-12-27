/**
 * FEAT-074 — disques reconnus à leur nom, hors volumes DBZ : Dragon Ball GT et coffret des films. Portage de `GtBox` et `MovieBox`
 * (light-core), qui font foi ; égalité vérifiée par test/discs.test.ts.
 */
const GT = String.raw`(?:dbgt|dragon[\s_.-]*ball[\s_.-]*gt)(?![a-z])`;
const GT_ANYWHERE = new RegExp(`(?<![a-z0-9])${GT}`, "i"), GT_FILE = new RegExp(String.raw`^\s*${GT}`, "i");
const GT_DISC = new RegExp(String.raw`(?<![a-z0-9])${GT}(?:[\s_.#-]|vol(?:ume)?|dis[ck]|disque|dvd|box)*(?:0*(\d{1,2})(?!\d)|(sp(?:ecial)?)(?![a-z0-9]))`, "i");
const GT_EPISODE = new RegExp(String.raw`^\s*${GT}[\s_.-]*(?:[eé]p(?:isode)?|e)?[\s_.-]*0*(\d{1,3})(?!\d)`, "i");
/** Fichier d'un titre de DVD (`DBGT_01_T07_FR.srt`) : `01` y est le disque, pas l'épisode. */
const GT_TITLE = new RegExp(String.raw`^\s*${GT}[\s_.-]*\d{1,2}[\s_-]+T\d{1,2}(?!\d)`, "i");

export const GT_NAME = "Dragon Ball GT", FILMS_NAME = "Dragon Ball, les films";
/** Disque du téléfilm et des bonus : pas d'épisode numéroté. */
export const GT_BONUS = 12, FIRST_TITLE = 3;
export const isGt = (text: string) => GT_ANYWHERE.test(text);
export const isKai = (text: string) => /(?<![a-z])(?:dbz)?kai(?![a-z])/i.test(text);
/** `dbgtsp` → `dbgt12` : une image nommée d'une façon sert à l'ISO nommé de l'autre. */
export const sameDisc = (plainName: string) => plainName.replace(/^(dbgt|dragonballgt)sp(?:ecial)?$/, `$1${GT_BONUS}`);
/** N° de disque GT (1 à 12) d'une étiquette ou d'un nom d'ISO ; `DBGT_SP` est le disque 12 (FEAT-084 S7). */
export function gtDisc(text: string): number | null { const m = GT_DISC.exec(text), n = m?.[2] ? GT_BONUS : Number(m?.[1] ?? 0); return n >= 1 && n <= GT_BONUS ? n : null; }
/** Premier et dernier épisode du disque ; null : aucun. */
export const gtEpisodes = (disc: number): [number, number] | null => (disc < 1 || disc > 11 ? null : disc < 10 ? [disc * 6 - 5, disc * 6] : disc === 10 ? [55, 59] : [60, 64]);
/** Le fichier appartient à GT ; il est celui de l'épisode. */
export const ownedByGt = (name: string) => GT_FILE.test(name);
export const gtEpisodeOf = (name: string): number | null => (GT_TITLE.test(name) ? null : Number(GT_EPISODE.exec(name)?.[1] ?? 0) || null);

export interface TitleInfo { title: number; chapters: number; ms: number }
/** null si les titres du disque sont ceux attendus, sinon ce qui ne va pas. L'ép. 64 n'a que 5 chapitres (disque 11), que Light refuse. */
export function gtProblem(disc: number, titles: TitleInfo[]): string | null {
  const [a, b] = gtEpisodes(disc)!, got = titles.filter((t) => t.title >= FIRST_TITLE), n = b - a + 1;
  if (got.length !== n || got.some((t, i) => t.title !== FIRST_TITLE + i)) return `titres ${got.map((t) => t.title).join(" ")} au lieu de ${n} à partir du ${FIRST_TITLE}`;
  const bad = got.find((t) => t.chapters < 5 || t.chapters > 6 || t.ms < 20 * 60_000 || t.ms > 30 * 60_000);
  return bad ? `titre ${bad.title} : ${bad.chapters} chapitres, ${Math.round(bad.ms / 1000)} s` : null;
}

const FILMS = [
  ["La Légende de Shenron", "Le Château du démon", "L'Aventure mystique"],
  ["À la poursuite de Garlic", "Le Robot des glaces", "Le Combat fratricide"],
  ["La Menace de Namek", "La Revanche de Cooler"],
  ["Cent mille guerriers de métal", "L'Offensive des cyborgs"],
  ["Broly le super guerrier", "Les Mercenaires de l'espace"],
  ["Rivaux dangereux", "Attaque Super Warrior !"],
  ["Fusions", "L'Attaque du dragon"],
  ["L'Armée du Ruban rouge"],
];
/** Disque du coffret des films (1 à 8) nommé par une étiquette ou un nom d'ISO. */
export function filmDisc(text: string): { number: number; films: string[] } | null {
  const n = Number(/(?<![a-z0-9])DS[ST]D[\s_-]*1037([1-8])(?![0-9])/i.exec(text)?.[1] ?? 0);
  return n ? { number: n, films: FILMS[n - 1]! } : null;
}
/** Les films sont les premiers titres, et les seuls de plus de 35 min. */
export function filmProblem(films: string[], titles: TitleInfo[]): string | null {
  const long = titles.filter((t) => t.ms >= 35 * 60_000).map((t) => t.title);
  return long.length === films.length && long.every((t, i) => t === i + 1) ? null : `titres de plus de 35 min : ${long.join(" ")} au lieu de ${films.length} film(s)`;
}

/** Titre français d'un épisode de GT, traduit du japonais (pas le titre officiel de la VF). */
export const gtTitle = (episode: number): string => GT_TITLES[episode - 1] ?? "";
const GT_TITLES = [
  "Les mystérieuses Dragon Balls apparaissent !! Goku redevient un enfant !?",
  "C'est moi l'héroïne ! Pan s'envole dans l'espace !!",
  "Quels radins !! Imegga, la planète des marchands",
  "Wanted !! Goku est recherché !?",
  "J'ai trouvé un costaud !! Ledgic, le garde du corps",
  "Ça va piquer un peu !? Goku dentiste",
  "Ma chérie d'amour !? Trunks est la mariée",
  "Goku s'y met aussi !! Le pouvoir des moustaches à fond",
  "Zut alors !! Goku fonce vers la planète piège !?",
  "Dansez et attaquez !? Bon Para Para !!",
  "La malédiction de Lud !? Pan changée en poupée",
  "L'oracle divin est bien embêtant !! Lud s'éveille",
  "C'est lui le chef !? Myu, le mystérieux savant",
  "Le rythme est parfait !? Comment vaincre Lud !!",
  "Puisque c'est comme ça !! La fugue de Pan !?",
  "M2, la planète des machines… Gill, un traître !?",
  "Laissez faire Pan ! Opération sauvetage de Goku !!",
  "Ce n'est pas dans les données !! Goku passe aux choses sérieuses",
  "En avant !! Rild, le plus puissant des mutants",
  "Incroyable !! Un raz-de-marée de métal s'abat sur Goku",
  "Quelle histoire !! Goku changé en plaque de métal",
  "L'ambition dévoilée !! Baby, la forme de vie maléfique",
  "Un danger caché !? L'épave et le mystérieux garçon",
  "La contre-attaque de Baby !! Les Saiyans pris pour cible !!",
  "Catastrophe !! Baby est apparu sur Terre",
  "Gohan et Goten… la pire des bagarres entre frères !?",
  "L'ambition accomplie !? Vegeta possédé",
  "Goku est de retour… toute la Terre contre moi !?",
  "Ça sent le roussi !? Le Super Saiyan 3 est vaincu !!",
  "Goku anéanti !? Me voilà mort",
  "Quelle surprise !? Le monde du jeu de l'oie s'effondre",
  "Rends-nous Goku !! Oob, le guerrier en colère",
  "Prends ça, Baby ! Le rayon mortel du nouvel Oob !!",
  "Transformation ratée !? Goku, le grand singe déchaîné !!",
  "Le plus fort !! Goku devient Super Saiyan 4 !!",
  "Un monstre immortel !? Baby, le grand singe maléfique",
  "Terrible !! Double K.-O. entre Baby et Goku !!",
  "Avec la force de tous… le retour du Super Saiyan 4",
  "Cette fois, c'est fini ! La disparition de Baby",
  "La Terre explose !! La grave décision de Piccolo",
  "Le championnat du monde des arts martiaux : qui succédera à Satan ?",
  "Meurs, Goku !! De puissants ennemis reviennent de l'enfer",
  "Les guerriers démoniaques de l'enfer ! Le retour de Cell et Freezer",
  "Le cyborg ultime ! La fusion des deux C-17",
  "Vite, Goku !! La grande évasion de l'enfer",
  "Choc frontal !! Super Saiyan 4 contre Super C-17",
  "Grand renversement ! La double attaque de Goku et C-18",
  "Quelle surprise ! Shenron devient un ennemi !?",
  "L'ennemi le plus fort !? Le dragon aux terribles coups bas",
  "La puissance saiyanne brisée !? Le dragon à cinq étoiles, la bête électrique",
  "Le dragon à six étoiles ! Trouvez le point faible de sa grande tornade",
  "Pan, attention ! La botte secrète du dragon à sept étoiles",
  "Pan a disparu !? Un Kamehameha décuplé et des larmes",
  "Une puissance de 6 000 degrés ! Le guerrier du soleil",
  "Bulma passe à l'action ! Le plan pour transformer Vegeta",
  "Après le soleil, le froid extrême ! Les dragons frères du feu et de la glace",
  "Une force écrasante !! Le dragon qui règne sur les dragons maléfiques",
  "La contre-attaque commence !! Dépasser le Super Saiyan 4",
  "Ami ou ennemi… Vegeta, le grand singe déchaîné",
  "Fusion !! Le Super Gogeta ultime",
  "Je gagnerai, c'est sûr ! Goku a avalé la boule à quatre étoiles",
  "Sauvez Goku ! L'arrivée du dernier allié",
  "Une victoire miraculeuse !! Goku a sauvé l'univers",
  "Adieu, Goku… jusqu'au jour où nous nous reverrons",
];
