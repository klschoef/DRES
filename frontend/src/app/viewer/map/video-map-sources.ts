import { AppConfig } from '../../app.config';
import { VideoMapInfo } from './video-map-geometry';
import { VideoMapSources } from './video-map-view';

/**
 * The addresses of the images of the map of a media collection on the DRES server. Every address carries the
 * version of the map, so that the browser may keep the images: a map that is generated again has other addresses.
 * The images of the arrangement by colour are asked for with a parameter of their own.
 */
export function videoMapSources(config: AppConfig): VideoMapSources {
  const collection = (info: VideoMapInfo) => `/collection/${encodeURIComponent(info.collectionId)}/map`;
  const version = (info: VideoMapInfo) => `?v=${encodeURIComponent(info.version)}` + (info.arrangement === 'COLOR' ? '&arrangement=color' : '');
  let crossOrigin: string | null = null;
  try {
    /* A page that is served by another server than the API (during development) has to ask for permission to use the images. */
    if (new URL(config.resolveApiUrl('/'), window.location.href).origin !== window.location.origin) {
      crossOrigin = 'use-credentials';
    }
  } catch (e) {
    crossOrigin = null;
  }
  return {
    overview: (info) => config.resolveApiUrl(`${collection(info)}/overview${version(info)}`),
    tile: (info, level, x, y) => config.resolveApiUrl(`${collection(info)}/tile/${level}/${x}/${y}${version(info)}`),
    crossOrigin,
  };
}
