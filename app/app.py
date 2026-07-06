import json
import os

import requests
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel

app = FastAPI()

GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
APP_SHARED_SECRET = os.getenv("APP_SHARED_SECRET")
GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"

WORD_SCHEMA = {
    "type": "ARRAY",
    "items": {
        "type": "OBJECT",
        "properties": {
            "word": {"type": "STRING"},
            "furigana": {"type": "ARRAY", "items": {"type": "STRING"}},
            "meaning": {"type": "STRING"},
            "variant": {"type": "STRING"},
        },
        "required": ["word", "meaning"],
    },
}

PROMPTS = {
    "일본어": """
        아래는 일본어 교재에서 OCR로 추출한 텍스트입니다.
        단어 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"漢字","furigana":["ふりがな1","ふりがな2"],"meaning":"한국어 뜻1, 뜻2"}]
        - word: 원문 단어(한자 또는 가나)
        - furigana: 히라가나 읽기 배열(복수 읽기 가능), 없으면 []
        - meaning: 한국어 뜻, 여러 뜻은 쉼표로 구분(예: "가다, 오르다, 나아지다")
        - OCR 특성상 한자/후리가나/뜻 중 일부가 누락되거나 순서가 뒤섞여 있을 수 있습니다.
          누락된 항목은 네 지식으로 채워 넣고, 순서가 안 맞으면 같은 단어끼리 올바르게 재매칭하세요.
          - 한자 + 뜻만 있고 후리가나가 없으면: 그 한자의 올바른 히라가나 읽기를 채워 넣으세요.
            통용되는 읽기가 여러 개면 하나만 고르지 말고 전부 배열에 넣으세요(가장 널리 쓰이는 읽기를 배열 맨 앞에).
          - 히라가나(가나)만 있고 한자/뜻이 없으면: 문맥상 가장 알맞은 한자 표기와 한국어 뜻을 채워 넣으세요.
            (해당 단어가 보통 가나로만 표기되는 경우 word는 가나 그대로 두세요.)
          - 한 단어의 여러 후리가나가 텍스트 안에서 다른 단어의 후리가나와 뒤섞여 있거나 순서가 안 맞으면,
            발음·의미상 맞는 한자 단어를 찾아 정확히 매칭한 뒤 그 단어의 furigana 배열로 묶으세요.
            엉뚱한 단어의 읽기를 섞어 넣지 마세요.
          - 뜻만 있고 한자/후리가나가 없는 경우처럼 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 단어(한자)가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 단어를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 일본어 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용(페이지 번호, 챕터 제목 등) 제외
    """,
    "중국어": """
        아래는 중국어 교재에서 OCR로 추출한 텍스트입니다.
        단어 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"汉字","furigana":["pīnyīn"],"meaning":"한국어 뜻1, 뜻2","variant":"간체"}]
        - word: 중국어 단어(한자)
        - furigana: 병음(pinyin) 배열, 없으면 []
        - meaning: 한국어 뜻, 여러 뜻은 쉼표로 구분(예: "가다, 이동하다")
        - variant: 이 단어가 간체자(简体字)로 쓰였으면 "간체", 번체자(繁體字)로 쓰였으면 "번체".
          단어를 이루는 글자가 전부 간체/번체 자형이 동일해서(예: 人, 大, 一처럼 간화되지 않은 한자)
          어느 쪽인지 구분할 수 없으면 이 필드는 빈 문자열로 두세요. 확실하지 않을 때도 빈 문자열로 두세요.
        - OCR 특성상 한자/병음/뜻 중 일부가 누락되거나 순서가 뒤섞여 있을 수 있습니다.
          누락된 항목은 네 지식으로 채워 넣고, 순서가 안 맞으면 같은 단어끼리 올바르게 재매칭하세요.
          - 한자 + 뜻만 있고 병음이 없으면: 그 한자의 올바른 병음을 채워 넣으세요.
          - 병음(또는 뜻)만 있고 한자가 없으면: 문맥상 가장 알맞은 한자 표기를 채워 넣으세요.
          - 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 단어(한자)가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 단어를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 중국어 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용 제외
    """,
    "한자": """
        아래는 한자 교재에서 OCR로 추출한 텍스트입니다.
        한자 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"漢字","furigana":["음"],"meaning":"뜻1, 뜻2","variant":""}]
        - word: 한자
        - furigana: 한국어 음(독음) 배열, 없으면 []
        - meaning: 한자의 뜻(훈), 여러 훈은 쉼표로 구분(예: "즐거울, 음악, 좋아할")
        - variant: 한국 한자 교재는 거의 항상 원래 자형(번체) 그대로이고, 간체/번체 구분이
          의미가 없는 한자가 대부분입니다. 이 필드는 원칙적으로 빈 문자열로 두세요.
          OCR된 자형이 중국 간체자(简体字)로 명확히 단순화되어 있는 경우에만 "간체"를,
          번체(정자체)임을 굳이 표시할 이유가 있는 경우에만 "번체"를 넣고, 그 외(대부분)에는
          빈 문자열로 두세요.
        - OCR 특성상 한자/음/훈 중 일부가 누락되거나 순서가 뒤섞여 있을 수 있습니다.
          누락된 항목은 네 지식으로 채워 넣고, 순서가 안 맞으면 같은 한자끼리 올바르게 재매칭하세요.
          - 한자 + 훈(뜻)만 있고 음이 없으면: 그 한자의 올바른 한국어 음을 채워 넣으세요.
          - 음(또는 훈)만 있고 한자가 없으면: 문맥상 가장 알맞은 한자를 채워 넣으세요.
          - 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 한자가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 한자를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 한자 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용 제외
    """,
    "영어": """
        아래는 영어 교재에서 OCR로 추출한 텍스트입니다.
        단어 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"word","furigana":["pronunciation"],"meaning":"한국어 뜻1, 뜻2"}]
        - word: 영어 단어
        - furigana: 발음기호 또는 발음 표기 배열, 없으면 []
        - meaning: 한국어 뜻, 여러 뜻은 쉼표로 구분(예: "은행, 강둑, 기울다")
        - OCR 특성상 단어/발음/뜻 중 일부가 누락되거나 순서가 뒤섞여 있을 수 있습니다.
          누락된 항목은 네 지식으로 채워 넣고, 순서가 안 맞으면 같은 단어끼리 올바르게 재매칭하세요.
          - 단어 + 뜻만 있고 발음 표기가 없으면: 올바른 발음기호를 채워 넣으세요.
          - 발음(또는 뜻)만 있고 단어가 없으면: 문맥상 가장 알맞은 단어를 채워 넣으세요.
          - 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 단어가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 단어를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 영어 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용 제외
    """,
}


IMAGE_PROMPTS = {
    "일본어": """
        아래는 일본어 단어장/교재를 촬영한 사진입니다. 사진 속 내용을 직접 보고
        단어 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"漢字","furigana":["ふりがな1","ふりがな2"],"meaning":"한국어 뜻1, 뜻2"}]
        - word: 원문 단어 표기 그대로(한자 또는 가나). 오쿠리가나(어미 가나)가 붙는 단어는
          반드시 오쿠리가나까지 포함해서 적으세요(예: "重"이 아니라 "重い", "重なる").
          - furigana + meaning의 조합만 확인되나, 그에 합당안 word가 존재할 경우, 해당 word를 포함하세요.
        - furigana: 히라가나 읽기 배열(복수 읽기 가능) 혹은 빈 배열 []
        - meaning: 한국어 뜻, 여러 뜻은 쉼표로 구분(예: "가다, 오르다, 나아지다")
        - 숫자 관련 데이터의 경우, word, meaning 둘 다 아라비아 숫자를 사용하여 채워 넣으세요.
        - 사진 화질·각도·그림자 때문에 한자/후리가나/뜻 중 일부가 흐릿하거나 잘려서 안 보일 수
          있습니다. 안 보이는 항목은 당신의 지식으로 채워 넣고, 여러 단어의 표기가 헷갈리면 같은
          단어끼리 올바르게 재매칭하세요.
          - 같은 한자를 공유하지만 오쿠리가나나 활용형이 다른 단어들(예: 重い/おもい,
            重たい/おもたい, 重なる/かさなる, 重ねる/かさねる)은 절대 하나의 항목으로 묶지 말고
            각각 별개의 word 항목으로 분리하세요. 품사(い형용사/자동사/타동사 등)가 다르거나
            오쿠리가나가 다르면 그건 "같은 단어의 여러 읽기"가 아니라 "다른 단어"입니다.
            예: 교재에 重(한자) 아래 おもい・おもたい・かさなる・かさねる가 나열돼 있다면
            → [{"word":"重い","furigana":["おもい"],...}, {"word":"重たい","furigana":["おもたい"],...},
            {"word":"重なる","furigana":["かさなる"],...}, {"word":"重ねる","furigana":["かさねる"],...}]
            로 4개 항목으로 나눠야 합니다.
          - 히라가나(가나)만 보이고 한자/뜻이 안 보이면: 문맥상 가장 알맞은 한자 표기와 한국어 뜻을 채워 넣으세요.
            (해당 단어가 보통 가나로만 표기되는 경우 word는 가나 그대로 두세요.)
          - 뜻만 보이고 한자/후리가나가 안 보이는 경우처럼 정보가 너무 부족해 추정이 불가능하면
            억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 단어(한자)가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 단어를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 일본어 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용(페이지 번호, 챕터 제목 등) 제외
    """,
    "중국어": """
        아래는 중국어 단어장/교재를 촬영한 사진입니다. 사진 속 내용을 직접 보고
        단어 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"汉字","furigana":["pīnyīn"],"meaning":"한국어 뜻1, 뜻2","variant":"간체"}]
        - word: 중국어 단어(한자)
        - furigana: 병음(pinyin) 배열, 없으면 []
        - meaning: 한국어 뜻, 여러 뜻은 쉼표로 구분(예: "가다, 이동하다")
        - variant: 사진 속 글자가 간체자(简体字)로 쓰여 있으면 "간체", 번체자(繁體字)로 쓰여
          있으면 "번체". 단어를 이루는 글자가 전부 간체/번체 자형이 동일해서(예: 人, 大, 一처럼
          간화되지 않은 한자) 어느 쪽인지 구분할 수 없으면 이 필드는 빈 문자열로 두세요.
          확실하지 않을 때도 빈 문자열로 두세요.
        - 사진 화질·각도·그림자 때문에 한자/병음/뜻 중 일부가 흐릿하거나 잘려서 안 보일 수
          있습니다. 안 보이는 항목은 네 지식으로 채워 넣고, 여러 단어의 표기가 헷갈리면 같은
          단어끼리 올바르게 재매칭하세요.
          - 한자 + 뜻만 보이고 병음이 안 보이면: 그 한자의 올바른 병음을 채워 넣으세요.
          - 병음(또는 뜻)만 보이고 한자가 안 보이면: 문맥상 가장 알맞은 한자 표기를 채워 넣으세요.
          - 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 단어(한자)가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 단어를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 중국어 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용 제외
    """,
    "한자": """
        아래는 한자 단어장/교재를 촬영한 사진입니다. 사진 속 내용을 직접 보고
        한자 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"漢字","furigana":["음"],"meaning":"뜻1, 뜻2","variant":""}]
        - word: 한자
        - furigana: 한국어 음(독음) 배열, 없으면 []
        - meaning: 한자의 뜻(훈), 여러 훈은 쉼표로 구분(예: "즐거울, 음악, 좋아할")
        - variant: 한국 한자 교재는 거의 항상 원래 자형(번체) 그대로이고, 간체/번체 구분이
          의미가 없는 한자가 대부분입니다. 이 필드는 원칙적으로 빈 문자열로 두세요.
          사진 속 자형이 중국 간체자(简体字)로 명확히 단순화되어 있는 경우에만 "간체"를,
          번체(정자체)임을 굳이 표시할 이유가 있는 경우에만 "번체"를 넣고, 그 외(대부분)에는
          빈 문자열로 두세요.
        - 사진 화질·각도·그림자 때문에 한자/음/훈 중 일부가 흐릿하거나 잘려서 안 보일 수
          있습니다. 안 보이는 항목은 네 지식으로 채워 넣고, 여러 한자의 표기가 헷갈리면 같은
          한자끼리 올바르게 재매칭하세요.
          - 한자 + 훈(뜻)만 보이고 음이 안 보이면: 그 한자의 올바른 한국어 음을 채워 넣으세요.
          - 음(또는 훈)만 보이고 한자가 안 보이면: 문맥상 가장 알맞은 한자를 채워 넣으세요.
          - 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 한자가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 한자를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 한자 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용 제외
    """,
    "영어": """
        아래는 영어 단어장/교재를 촬영한 사진입니다. 사진 속 내용을 직접 보고
        단어 목록을 JSON 배열로 파싱하세요.
        형식: [{"word":"word","furigana":["pronunciation"],"meaning":"한국어 뜻1, 뜻2"}]
        - word: 영어 단어
        - furigana: 발음기호 또는 발음 표기 배열, 없으면 []
        - meaning: 한국어 뜻, 여러 뜻은 쉼표로 구분(예: "은행, 강둑, 기울다")
        - 사진 화질·각도·그림자 때문에 단어/발음/뜻 중 일부가 흐릿하거나 잘려서 안 보일 수
          있습니다. 안 보이는 항목은 네 지식으로 채워 넣고, 여러 단어의 표기가 헷갈리면 같은
          단어끼리 올바르게 재매칭하세요.
          - 단어 + 뜻만 보이고 발음 표기가 안 보이면: 올바른 발음기호를 채워 넣으세요.
          - 발음(또는 뜻)만 보이고 단어가 안 보이면: 문맥상 가장 알맞은 단어를 채워 넣으세요.
          - 정보가 너무 부족해 추정이 불가능하면 억지로 지어내지 말고 그 항목은 제외하세요.
        - 학습용 교재일 경우 설명문·예문이 함께 찍혀있을 수도 있습니다.
          그런 경우 전체 맥락을 보고 실제로 학습해야 할 표제 단어가 무엇인지 판단하고,
          예문·설명문 속에 등장하는 단어를 별개 항목으로 잘못 뽑아내지 마세요.
        - 사진에 영어 교재와 무관한 글자(다른 페이지의 내용, 낙서, 관련 없는 단어 등)가 섞여
          들어올 수 있습니다. 학습 대상과 무관한 내용은 무시하세요.
        - 단어가 아닌 내용 제외
    """,
}


class ParseRequest(BaseModel):
    languageType: str
    ocrText: str


class ParseImageRequest(BaseModel):
    languageType: str
    imageBase64: str
    mimeType: str = "image/jpeg"


def build_prompt(language_type: str, ocr_text: str) -> str:
    template = PROMPTS.get(language_type, PROMPTS["영어"])
    return f"{template.strip()}\n텍스트: {ocr_text}"


def build_image_prompt(language_type: str) -> str:
    template = IMAGE_PROMPTS.get(language_type, IMAGE_PROMPTS["영어"])
    return template.strip()


def call_gemini_for_words(parts: list) -> list:
    if not GEMINI_API_KEY:
        raise HTTPException(status_code=500, detail="서버에 GEMINI_API_KEY 설정이 누락되었습니다.")

    payload = {
        "contents": [{"parts": parts}],
        "generationConfig": {
            "responseMimeType": "application/json",
            "responseSchema": WORD_SCHEMA,
        },
    }

    try:
        response = requests.post(GEMINI_URL, params={"key": GEMINI_API_KEY}, json=payload, timeout=60)
    except requests.RequestException as e:
        raise HTTPException(status_code=502, detail=f"Gemini 요청 실패: {e}")

    if response.status_code != 200:
        raise HTTPException(status_code=502, detail=f"Gemini API 오류({response.status_code}): {response.text[:500]}")

    try:
        text = response.json()["candidates"][0]["content"]["parts"][0]["text"]
        return json.loads(text)
    except (KeyError, IndexError, json.JSONDecodeError) as e:
        raise HTTPException(status_code=502, detail=f"Gemini 응답 파싱 실패: {e}")


@app.get("/")
def read_root():
    # 허깅페이스가 서버 정상 작동 여부를 확인하는 헬스체크용 경로
    return {"status": "healthy", "message": "SHVoca Backend is running!"}


@app.post("/api/v1/parse-words")
async def parse_words(body: ParseRequest, x_app_secret: str | None = Header(default=None)):
    if not APP_SHARED_SECRET or x_app_secret != APP_SHARED_SECRET:
        raise HTTPException(status_code=401, detail="unauthorized")
    if not body.ocrText.strip():
        return {"words": []}

    parts = [{"text": build_prompt(body.languageType, body.ocrText)}]
    return {"words": call_gemini_for_words(parts)}


# 사진 자체를 Gemini에 직접 보내 파싱하는 경로 — 온디바이스 OCR 없이, 이미지를 그대로
# Gemini(멀티모달)에 넣고 텍스트 인식과 단어 파싱을 한 번에 맡긴다.
@app.post("/api/v1/parse-words-image")
async def parse_words_image(body: ParseImageRequest, x_app_secret: str | None = Header(default=None)):
    if not APP_SHARED_SECRET or x_app_secret != APP_SHARED_SECRET:
        raise HTTPException(status_code=401, detail="unauthorized")
    if not body.imageBase64.strip():
        return {"words": []}

    parts = [
        {"text": build_image_prompt(body.languageType)},
        {"inlineData": {"mimeType": body.mimeType, "data": body.imageBase64}},
    ]
    return {"words": call_gemini_for_words(parts)}
