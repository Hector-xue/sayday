// 单词卡的几块，学词、复习、词库详情共用：词头（词 + 音标 + 发音）、释义（按词性分行，词性写中文）、例句（带“听例句”）
import type { CSSProperties } from 'react'
import { meaningGroups, type Sentence } from '../lib/content'
import type { Accent } from '../lib/tts'
import { PlayButton } from './PlayButton'
import { Tappable } from './Tappable'

/** 词头：长词按字母数缩小字号放进一行（--len，见 .word-big）；音标后面跟发音按钮 */
export function WordHead({ w, ipa, accent, max }: { w: string; ipa?: string; accent: Accent; max?: number }) {
  const style = { '--len': w.length, ...(max ? { '--max': `${max}px` } : {}) } as CSSProperties
  return (
    <div className="word-head">
      <div className="word-big" style={style}>{w}</div>
      <div className="word-sub">
        {ipa && <span className="ipa">/{ipa}/</span>}
        <PlayButton small text={w} clip={{ text: w, word: w }} accent={accent} />
      </div>
    </div>
  )
}

/** 释义：一种词性一行（“形容词  易受影响的，易感动的”）；brief = 只放常用的几个意思 */
export function Meaning({ zh, brief = false }: { zh: string; brief?: boolean }) {
  const groups = meaningGroups(zh, brief)
  return (
    <div className="meaning">
      {groups.map((g, i) => (
        <p key={i}>{g.pos && <span className="pos">{g.pos}</span>}<span className="sv">{g.senses.join('，')}</span></p>
      ))}
    </div>
  )
}

/** 例句：要学的词标出来、每个词能点开查义；没有人工译文的只放英文；给了口音就带“听例句” */
export function Example({ s, word, showZh = true, accent }: { s?: Sentence; word: string; showZh?: boolean; accent?: Accent }) {
  if (!s) return null
  return (
    <div className="example">
      <p className="en"><Tappable text={s.en} highlight={word} /></p>
      {showZh && s.zh && <p className="zh">{s.zh}</p>}
      {accent && (
        <div className="ex-play">
          <PlayButton small text={s.en} clip={{ text: s.en, sentenceId: s.id }} accent={accent} label="听例句" />
          <span>听例句</span>
        </div>
      )}
    </div>
  )
}
