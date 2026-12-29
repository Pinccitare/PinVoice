import { describe, expect, it } from 'vitest';
import { DEFAULT_TEMPLATES } from '../data/defaultTemplates';
import {
  filterNonEmptyBlocks,
  isBlockContentEmpty,
  renderEvolutionBlocks,
  sanitizeForHospub,
  stripLeadingBlockTitle,
} from '../lib/renderer';

describe('renderer — omissão de blocos vazios e ordem customizada', () => {
  it('identifica corretamente strings vazias e placeholders como vazios', () => {
    expect(isBlockContentEmpty('')).toBe(true);
    expect(isBlockContentEmpty('   \n  ')).toBe(true);
    expect(isBlockContentEmpty('Não informado.')).toBe(true);
    expect(isBlockContentEmpty('Sem dados')).toBe(true);
    expect(isBlockContentEmpty('Sem antecedentes relatados no áudio.')).toBe(true);
    expect(isBlockContentEmpty('Sem exames complementares citados.')).toBe(true);
    expect(isBlockContentEmpty('Nenhum exame mencionado no áudio.')).toBe(true);
    expect(isBlockContentEmpty('Sem dados clínicos.')).toBe(true);
    expect(isBlockContentEmpty('Apenas conversa informal.')).toBe(true);
    expect(isBlockContentEmpty('N/A')).toBe(true);
    expect(isBlockContentEmpty('---')).toBe(true);
    expect(isBlockContentEmpty('Paciente afebril, eupneico.')).toBe(false);
  });

  it('preserva negativas clínicas reais e não as trata como blocos vazios', () => {
    expect(isBlockContentEmpty('Nenhuma alergia relatada.')).toBe(false);
    expect(isBlockContentEmpty('Sem dor torácica relatada.')).toBe(false);
    expect(
      isBlockContentEmpty('Não há sinais de infecção ou alterações pertinentes.'),
    ).toBe(false);
    expect(isBlockContentEmpty('Sem febre, tosse ou dispneia relatados.')).toBe(false);
    expect(isBlockContentEmpty('Nenhuma alteração em exames citados.')).toBe(false);
    expect(isBlockContentEmpty('Paciente afebril, eupneico.')).toBe(false);
  });

  it('omite blocos não preenchidos e respeita a ordem reordenada dos blocos', () => {
    const base = structuredClone(DEFAULT_TEMPLATES[0]); // Clínica
    // Reordena colocando CONDUTAS/PROGRAMAÇÃO antes de EVOLUÇÃO MÉDICA HOSPITALAR
    const conduta = base.blocks.find((b) => b.id === 'condutas')!;
    const cabecalho = base.blocks.find((b) => b.id === 'cabecalho')!;
    const exameFisico = base.blocks.find((b) => b.id === 'exame_fisico')!;
    const exames = base.blocks.find((b) => b.id === 'exames_complementares')!;
    base.blocks = [conduta, cabecalho, exameFisico, exames];

    const rendered = renderEvolutionBlocks(base, {
      cabecalho: 'João Elias, 54 anos, sexo masculino.\nDIH: 20/11/2026',
      exame_fisico: 'Geral: BEG, corado, hidratado.\nAR: MV+ sem RA.',
      exames_complementares: 'Não informado',
      condutas: 'Manejo Infeccioso: Manter Ceftriaxona D4.',
    });

    expect(rendered).not.toContain('EXAMES COMPLEMENTARES');
    expect(rendered).not.toContain('Não informado');
    expect(rendered.indexOf('CONDUTAS/PROGRAMAÇÃO')).toBeLessThan(
      rendered.indexOf('EVOLUÇÃO MÉDICA HOSPITALAR'),
    );
    expect(rendered.indexOf('EVOLUÇÃO MÉDICA HOSPITALAR')).toBeLessThan(
      rendered.indexOf('EXAME FÍSICO'),
    );
  });

  it('filtra blocos vazios do mapa de conteúdo', () => {
    const filtered = filterNonEmptyBlocks({
      identificacao: 'Maria, 32a',
      subjetivo: '   ',
      exames_complementares: 'Sem relato.',
    });
    expect(filtered).toEqual({ identificacao: 'Maria, 32a' });
  });

  it('remove título duplicado com variações de travessão e hífen no início do bloco', () => {
    expect(stripLeadingBlockTitle('S — SUBJETIVO', 'S-SUBJETIVO: Paciente')).toBe(
      'Paciente',
    );
    expect(stripLeadingBlockTitle('S — SUBJETIVO', 'S — SUBJETIVO: Paciente')).toBe(
      'Paciente',
    );
    expect(stripLeadingBlockTitle('S — SUBJETIVO', 'S - SUBJETIVO: Paciente')).toBe(
      'Paciente',
    );
  });

  it('remove título duplicado no início do bloco e normaliza quebras de linha no exame físico e hipóteses', () => {
    const aps = DEFAULT_TEMPLATES.find((t) => t.id === 'aps')!;
    const rendered = renderEvolutionBlocks(aps, {
      cabecalho: 'EVOLUÇÃO MÉDICA — APS: Silvana, 38 anos.',
      subjetivo: 'S — SUBJETIVO: Relata manchas vermelhas há 2 dias.',
      objetivo:
        'O — OBJETIVO: Exame Físico Geral: BEG, corada. Neuro: Glasgow 15. ACV: RCR 2T. AR: MV+ sem RA.',
      avaliacao:
        'A — AVALIAÇÃO: 1. Exantema agudo — a) início há 2 dias b) sem febre c) hipótese viral?',
    });

    expect(rendered).not.toContain('S — SUBJETIVO:');
    expect(rendered).not.toContain('O — OBJETIVO:');
    expect(rendered).not.toContain('EVOLUÇÃO MÉDICA — APS:');
    expect(rendered).toContain('Geral: BEG, corada.\nNeuro: Glasgow 15.\nACV: RCR 2T.\nAR: MV+ sem RA.');
    expect(rendered).toContain('1. Exantema agudo\na) início há 2 dias\nb) sem febre\nc) hipótese viral?');
  });

  it('normaliza marcadores de lista e espaços múltiplos horizontais na escrita clínica', () => {
    const clinica = DEFAULT_TEMPLATES.find((t) => t.id === 'clinica')!;
    const rendered = renderEvolutionBlocks(clinica, {
      hda: 'Paciente   refere  cefaleia  frontal   há 3 dias.',
      pendencias: '• Solicitar hemograma\n• Reavaliar em 24h',
    });

    expect(rendered).toContain('Paciente refere cefaleia frontal há 3 dias.');
    expect(rendered).toContain('- Solicitar hemograma\n- Reavaliar em 24h');
  });

  it('renderiza o formato PS (QP, HDA, HPP, HÁBITOS/MUC, EX. FÍSICO com hífens, HD e CD)', () => {
    const ps = DEFAULT_TEMPLATES.find((t) => t.id === 'ps')!;
    const rendered = renderEvolutionBlocks(ps, {
      qp: 'Dor abdominal há 1 dia.',
      hda: 'Refere dor em epigástrio de início súbito.',
      hpp: 'HAS.',
      habitos_muc: 'Losartana 50mg/dia.',
      exame_fisico:
        'EX. FÍSICO: - GERAL: BEG, EUPNEICO; - NEURO: GLASGOW 15; - ABD: PLANO, FLÁCIDO, RHA (+), INOCENTE',
      hipoteses: 'Dispepsia aguda.',
      condutas: 'Omeprazol EV e reavaliação.',
    });

    expect(rendered).toContain('QP:\nDor abdominal há 1 dia.');
    expect(rendered).toContain('HDA:\nRefere dor em epigástrio de início súbito.');
    expect(rendered).toContain('HPP:\nHAS.');
    expect(rendered).toContain('HÁBITOS/MUC:\nLosartana 50mg/dia.');
    expect(rendered).toContain(
      'EX. FÍSICO:\n- GERAL: BEG, EUPNEICO;\n- NEURO: GLASGOW 15;\n- ABD: PLANO, FLÁCIDO, RHA (+), INOCENTE',
    );
    expect(rendered).toContain('HD:\nDispepsia aguda.');
    expect(rendered).toContain('CD:\nOmeprazol EV e reavaliação.');
  });
});

describe('sanitizeForHospub', () => {
  it('remove markdown, emojis e normaliza bullets/travessões', () => {
    const dirty = '## **EXAME FÍSICO** 🩺\n• PA 120x80 — FC 76 bpm\r\n`D4 Ceftriaxona`';
    const clean = sanitizeForHospub(dirty, { asciiOnly: false });
    expect(clean).toBe('EXAME FÍSICO\n- PA 120x80 - FC 76 bpm\nD4 Ceftriaxona');
  });

  it('remove bold/sublinhado multilinha sem perder texto', () => {
    const dirty = '**bold\ntext** e __mais\ndetalhes__';
    expect(sanitizeForHospub(dirty)).toBe('bold\ntext e mais\ndetalhes');
  });

  it('remove diacríticos e caracteres não-ASCII quando asciiOnly = true', () => {
    const text = 'IDENTIFICAÇÃO:\nEvolução clínica — atenção à função hepática.';
    const ascii = sanitizeForHospub(text, { asciiOnly: true });
    expect(ascii).toBe('IDENTIFICACAO:\nEvolucao clinica - atencao a funcao hepatica.');
  });

  it('translitera símbolos clínicos sem corromper doses/operadores quando asciiOnly = true', () => {
    const text =
      'Levotiroxina 50 µg/dia (μg), SpO2 ≥ 95%, leucócitos ≤ 3, K ± 0,1, SC 1,8 m², vol 10 cm³, Tax 38,5°C → alta. 2 × 3 ÷ 1 ≈ 6 ≠ 5 · ok.';
    const ascii = sanitizeForHospub(text, { asciiOnly: true });
    expect(ascii).toBe(
      'Levotiroxina 50 mcg/dia (mcg), SpO2 >= 95%, leucocitos <= 3, K +/- 0,1, SC 1,8 m2, vol 10 cm3, Tax 38,5oC -> alta. 2 x 3 / 1 ~ 6 != 5 . ok.',
    );
  });

  it('preserva prefixo micro em unidades não-grama quando asciiOnly = true', () => {
    expect(sanitizeForHospub('10 µL e 50 µmol/L', { asciiOnly: true })).toBe(
      '10 uL e 50 umol/L',
    );
  });
});
