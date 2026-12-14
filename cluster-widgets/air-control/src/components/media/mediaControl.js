import { getState, subscribe } from '../../state.js';
import { div, span, button } from '../../utils/createElement.js';

/* Tela "Mídia" (protótipo 2 · Console).
   Capa à esquerda, metadados à direita e barra de transporte segmentada.
   Os dados chegam do Kotlin por window.media(...); aqui só desenhamos. */

const ICONS = {
    previous: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M6 5h2v14H6z"/><path d="M20 5v14L9.5 12z"/></svg>',
    next: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M16 5h2v14h-2z"/><path d="M4 5v14l10.5-7z"/></svg>',
    play: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>',
    pause: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M7 5h4v14H7zM14 5h4v14h-4z"/></svg>',
    note: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18V6l10-2v12"/><circle cx="6.5" cy="18" r="2.5"/><circle cx="16.5" cy="16" r="2.5"/></svg>',
    playlist: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 7h16M4 12h10M4 17h7"/><path d="M17 14v5"/><circle cx="17" cy="20" r="1.6" fill="currentColor" stroke="none"/><circle cx="13" cy="21" r="1.6" fill="currentColor" stroke="none"/></svg>',
};

function glyph(name, className) {
    const el = span({ className: className || 'media-glyph' });
    el.innerHTML = ICONS[name] || '';
    return el;
}

function createSegment(action, label, iconName) {
    const iconWrap = span({ className: 'media-seg-icon' });
    iconWrap.innerHTML = ICONS[iconName];
    const labelEl = span({ className: 'media-seg-label', children: [label] });
    const el = button({
        className: 'media-seg',
        'data-action': action,
        children: [iconWrap, labelEl],
    });
    return { el: el, iconWrap: iconWrap, labelEl: labelEl };
}

export function createMediaScreen() {
    const screen = div({ className: 'media-screen' });
    const safe = div({ className: 'media-safe' });

    // --- capa ---
    const art = div({ className: 'media-art' });
    art.appendChild(glyph('note', 'media-art-placeholder'));

    // --- metadados ---
    const title = div({ className: 'media-title' });
    const artist = div({ className: 'media-artist' });
    const album = div({ className: 'media-album' });
    const playlistText = span({ className: 'media-playlist-text' });
    const playlist = div({
        className: 'media-playlist',
        children: [glyph('playlist', 'media-playlist-icon'), playlistText],
    });

    const meta = div({
        className: 'media-meta',
        children: [title, artist, album, playlist],
    });

    const now = div({ className: 'media-now', children: [art, meta] });

    // --- barra de transporte ---
    const previous = createSegment('previous', 'Anterior', 'previous');
    const playPause = createSegment('playpause', 'Pausar', 'pause');
    const next = createSegment('next', 'Próxima', 'next');

    const transport = div({
        className: 'media-transport',
        children: [previous.el, playPause.el, next.el],
    });

    const emptyState = div({ className: 'media-empty-state' });
    const hint = div({ className: 'media-hint', children: ['ENTER aciona · BACK volta'] });

    safe.appendChild(now);
    safe.appendChild(transport);
    safe.appendChild(emptyState);
    safe.appendChild(hint);
    screen.appendChild(safe);

    const render = () => {
        const status = getState('mediaStatus') || '';
        const titleValue = getState('mediaTitle') || '';
        const artistValue = getState('mediaArtist') || '';
        const albumValue = getState('mediaAlbum') || '';
        const playlistValue = getState('mediaPlaylist') || '';
        const artValue = getState('mediaArt') || '';
        const playing = !!getState('mediaPlaying');
        const focus = getState('mediaFocus') || 'playpause';

        const empty = status === 'no_access' || status === 'no_session';
        screen.classList.toggle('is-empty', empty);

        if (status === 'no_access') {
            emptyState.textContent = 'Acesso a notificações desligado';
        } else if (status === 'no_session') {
            emptyState.textContent = 'Sem mídia';
        } else {
            emptyState.textContent = '';
        }

        title.textContent = titleValue || 'Sem título';
        artist.textContent = artistValue;
        album.textContent = albumValue;
        artist.style.display = artistValue ? '' : 'none';
        album.style.display = albumValue ? '' : 'none';

        playlist.style.display = playlistValue ? '' : 'none';
        playlistText.textContent = playlistValue;

        if (artValue) {
            art.style.backgroundImage = 'url("' + artValue + '")';
            art.classList.add('has-art');
        } else {
            art.style.backgroundImage = '';
            art.classList.remove('has-art');
        }

        playPause.iconWrap.innerHTML = ICONS[playing ? 'pause' : 'play'];
        playPause.labelEl.textContent = playing ? 'Pausar' : 'Tocar';

        [previous, playPause, next].forEach(function(part) {
            part.el.classList.toggle(
                'focused',
                part.el.getAttribute('data-action') === focus
            );
        });
    };

    const watchedKeys = [
        'mediaStatus', 'mediaTitle', 'mediaArtist', 'mediaAlbum',
        'mediaPlaylist', 'mediaArt', 'mediaPlaying', 'mediaFocus',
    ];
    const unsubscribers = watchedKeys.map(function(key) {
        return subscribe(key, render);
    });

    render();

    screen.cleanup = function() {
        unsubscribers.forEach(function(unsubscribe) { unsubscribe(); });
    };

    return screen;
}
