import { readZip } from "./zip-reader";

/**
 * Logos of teams from a ZIP file with one folder per team: the folder is named like the team and contains the logo
 * of the team. The name of the image does not matter; of several images in a folder, the first by name is used.
 */

/** A logo from a ZIP file. */
export interface TeamLogo {
  /** Name of the folder the logo is in, i.e., the name of the team. */
  folder: string;
  /** Path of the logo in the ZIP file. */
  name: string;
  /** The logo as data URL. */
  data: string;
}

/** File extensions of the images that are taken from the ZIP file as logos. */
const IMAGE_TYPES: { [extension: string]: string } = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  gif: 'image/gif',
  webp: 'image/webp',
  bmp: 'image/bmp',
  svg: 'image/svg+xml',
};

/** Longest side of a logo in pixels; larger logos are scaled down (the server stores at most 500 pixels). */
const LOGO_SIZE = 500;

/** Returns the MIME type of an image by its path in the ZIP file, or null, if the file is not an image. */
export function imageTypeOf(path: string): string | null {
  const file = path.substring(path.lastIndexOf('/') + 1);
  const dot = file.lastIndexOf('.');
  if (dot < 1 || file.startsWith('.')) {
    return null; /* No extension, or a hidden file (e.g., the '._logo.png' files macOS adds). */
  }
  return IMAGE_TYPES[file.substring(dot + 1).toLowerCase()] ?? null;
}

/** Returns the name of the folder a file of the ZIP file is in, or null for a file at the top level. */
export function folderOf(path: string): string | null {
  const parts = path.split('/').filter((part) => part.length > 0);
  return parts.length > 1 ? parts[parts.length - 2] : null;
}

/** Returns the name of a team without its trailing number (e.g., "prakvit" for "prakvit1"). */
export function teamGroupName(name: string): string {
  const group = name.replace(/\d+$/, '').replace(/[ \-_.]+$/, '');
  return group.length > 0 ? group : name;
}

/**
 * Finds the logo for a team: the logo in the folder named like the team, else the logo in the folder named like
 * the team without its trailing number (e.g., folder "prakvit" for team "prakvit1").
 *
 * @param logos The logos by the lower-case name of their folder, as returned by readTeamLogos().
 * @param teamName The name of the team.
 */
export function findTeamLogo(logos: Map<string, TeamLogo>, teamName: string): TeamLogo | null {
  const name = (teamName ?? '').trim().toLowerCase();
  return logos.get(name) ?? logos.get(teamGroupName(name)) ?? null;
}

/**
 * Reads the logos from a ZIP file with one folder per team.
 *
 * @param file The ZIP file.
 * @return The logos by the lower-case name of their folder.
 * @throws Error If the file is not a ZIP file that can be read.
 */
export async function readTeamLogos(file: File): Promise<Map<string, TeamLogo>> {
  const entries = await readZip(
    await file.arrayBuffer(),
    (path) => !path.startsWith('__MACOSX/') && imageTypeOf(path) != null && folderOf(path) != null
  );

  /* One logo per folder: the first image by name. */
  const first = new Map<string, { path: string; data: ArrayBuffer }>();
  for (const entry of entries) {
    const key = folderOf(entry.name).toLowerCase();
    const known = first.get(key);
    if (known == null || entry.name.localeCompare(known.path) < 0) {
      first.set(key, { path: entry.name, data: entry.data });
    }
  }

  const logos = new Map<string, TeamLogo>();
  for (const key of Array.from(first.keys())) {
    const image = first.get(key);
    const blob = new Blob([image.data], { type: imageTypeOf(image.path) });
    logos.set(key, { folder: folderOf(image.path), name: image.path, data: await toLogo(blob) });
  }
  return logos;
}

/**
 * Converts an image to a data URL. Large logos are scaled down, so that a template with many logos can be saved.
 */
function toLogo(image: Blob): Promise<string> {
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error('A logo in the ZIP file cannot be read.'));
    reader.onload = () => {
      const original = reader.result as string;
      const element = new Image();
      element.onerror = () => resolve(original);
      element.onload = () => {
        try {
          const longest = Math.max(element.naturalWidth, element.naturalHeight);
          if (longest <= LOGO_SIZE) {
            resolve(original);
            return;
          }
          const scale = LOGO_SIZE / longest;
          const canvas = document.createElement('canvas');
          canvas.width = Math.max(1, Math.round(element.naturalWidth * scale));
          canvas.height = Math.max(1, Math.round(element.naturalHeight * scale));
          canvas.getContext('2d').drawImage(element, 0, 0, canvas.width, canvas.height);
          resolve(canvas.toDataURL('image/png'));
        } catch (e) {
          resolve(original);
        }
      };
      element.src = original;
    };
    reader.readAsDataURL(image);
  });
}
