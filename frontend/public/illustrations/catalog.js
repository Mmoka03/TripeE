const find = (selector) => document.querySelector(selector);
const dialog = find('dialog');
const search = find('input[type=search]');
const grid = find('#grid');
const status = find('#status');
const normalize = (value) =>
  value
    .normalize('NFKC')
    .toLowerCase()
    .replace(/[\s·_-]/g, '');
let group = '전체';

function preview(entry) {
  const src = entry.code + '.svg';
  find('#name').textContent = entry.label;
  find('#keywords').textContent = entry.keywords;
  find('code').textContent = entry.code;
  find('#feedback').textContent = '';
  find('a').href = src;
  find('section').replaceChildren(
    ...[38, 44, 64, 128].map((size) => {
      const figure = document.createElement('figure');
      const image = new Image(size, size);
      image.src = src;
      image.alt = '';
      const caption = document.createElement('figcaption');
      caption.textContent = size + 'px';
      figure.append(image, caption);
      return figure;
    }),
  );
  dialog.showModal();
}

find('#close').onclick = () => dialog.close();
find('#copy').onclick = async () => {
  try {
    await navigator.clipboard.writeText(find('code').textContent);
    find('#feedback').textContent = '코드를 복사했어요.';
  } catch {
    find('#feedback').textContent = '코드를 선택한 뒤 직접 복사해 주세요.';
  }
};
find('#mono').onchange = (e) => document.body.classList.toggle('mono', e.target.checked);

function mount(entries) {
  const nav = find('nav');
  for (const name of new Set(['전체', ...entries.map((entry) => entry.group)])) {
    const tab = document.createElement('button');
    tab.textContent = name;
    tab.onclick = () => {
      group = name;
      render();
    };
    nav.append(tab);
  }

  const cards = entries.map((entry) => {
    const button = document.createElement('button');
    const img = new Image(64, 64);
    img.alt = '';
    img.src = entry.code + '.svg';
    button.append(img, entry.label);
    button.onclick = () => preview(entry);
    const keys = [entry.code, entry.label, entry.keywords, entry.group].map(normalize);
    return { entry, button, keys };
  });
  function render() {
    for (const button of nav.children)
      button.setAttribute('aria-pressed', String(button.textContent === group));
    const words = search.value.trim().split(/\s+/).map(normalize);
    const shown = cards.filter(
      ({ entry, keys }) =>
        (group === '전체' || entry.group === group) &&
        words.every((word) => keys.some((key) => key.includes(word))),
    );
    find('#count').textContent = shown.length + '종';
    grid.replaceChildren(...shown.map((c) => c.button));
    status.textContent = shown.length
      ? '그림을 누르면 크기별 미리보기와 삽화 코드를 확인할 수 있어요.'
      : '일치하는 그림이 없어요. 전체 분류에서 다른 이름이나 경험으로 검색해 보세요.';
  }
  search.oninput = () => {
    group = '전체';
    render();
  };
  render();
}
try {
  const res = await fetch('./catalog.json');
  if (!res.ok) throw new Error();
  mount(await res.json());
} catch {
  status.textContent = '삽화 목록을 불러오지 못했어요. 개발 서버에서 다시 열어 주세요.';
}
