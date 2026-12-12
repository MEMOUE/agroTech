import { getCountries, getCountryCallingCode, type CountryCode } from 'libphonenumber-js';

export interface IndicatifPays {
  iso2: CountryCode;
  indicatif: string;
  nom: string;
  drapeau: string;
}

function drapeau(iso2: string): string {
  return [...iso2.toUpperCase()]
    .map(c => String.fromCodePoint(0x1f1e6 + c.charCodeAt(0) - 'A'.charCodeAt(0)))
    .join('');
}

const nomsPays = new Intl.DisplayNames(['fr'], { type: 'region' });

/** Tous les pays (libphonenumber-js, source exhaustive et maintenue), triés par nom français. */
export const INDICATIFS_PAYS: IndicatifPays[] = getCountries()
  .map(iso2 => ({
    iso2,
    indicatif: `+${getCountryCallingCode(iso2)}`,
    nom: nomsPays.of(iso2) ?? iso2,
    drapeau: drapeau(iso2),
  }))
  .sort((a, b) => a.nom.localeCompare(b.nom, 'fr'));
