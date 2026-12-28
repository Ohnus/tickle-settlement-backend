# 💰 Tickle Settlement

> **팀 프로젝트 '티클'의 정산 도메인을 다시 설계한 개인 프로젝트**

Tickle Settlement는 부트캠프 팀 프로젝트 [티클(TicketCloud)](https://github.com/GOORM-HIGH/tickle-backend)에서 담당했던 정산 도메인을 처음부터 다시 구현한 프로젝트입니다.  
1분 주기 배치로 '유사 실시간'을 흉내 내던 구조를 **예매 즉시 건별 정산 생성 + 일·월 1회 집계 배치**로 바꾸고, 배치 구현 방식(Tasklet vs Chunk)을 **실측으로 비교해 결정**했습니다.

### 기술 스택
**Backend**  
![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk) ![Spring Boot](https://img.shields.io/badge/SpringBoot-3.5-6DB33F?logo=springboot&logoColor=white) ![Spring Batch](https://img.shields.io/badge/Spring%20Batch-6DB33F?logo=spring&logoColor=white) ![Spring Security](https://img.shields.io/badge/Spring%20Security-6DB33F?logo=springsecurity&logoColor=white) ![JPA](https://img.shields.io/badge/JPA-59666C?logo=hibernate&logoColor=white) ![MyBatis](https://img.shields.io/badge/MyBatis-000000?logoColor=white)

**Infra & Test**  
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17.6-4169E1?logo=postgresql&logoColor=white) ![Redis](https://img.shields.io/badge/Redis-DC382D?logo=redis&logoColor=white) ![Docker](https://img.shields.io/badge/Docker-2496ED?logo=docker&logoColor=white) ![Testcontainers](https://img.shields.io/badge/Testcontainers-291A3F?logoColor=white)

**AI Tool**  
![Claude Code](https://img.shields.io/badge/Claude%20Code-D97757?logo=claude&logoColor=white)

---

## 📌 재구현 배경

### **기존 구현**
팀 프로젝트(2025.07 ~ 2025.09) 당시 "판매자에게 정산 현황을 실시간으로 보여주자"는 목표로, `예매 → 건별 → 일간 → 주간 → 월간` 각 단계를 **1분 주기 배치**로 실행함.  
처음엔 Tasklet 안에서 예매 데이터를 조회해 수수료 계산 등을 애플리케이션에서 처리했는데, 데이터가 수백만 건으로 늘자 **OOM**이 발생함. 이를 "Tasklet은 대용량에 맞지 않는 구조"로 판단해 Chunk(Offset → Keyset)로 전환함.
</br>
</br>

### **문제**
- **실시간이 아니었음**: 1분 배치는 결국 최대 1분 지연된 과거 데이터를 보여주는 '유사 실시간'.
- **배치가 아니라 폴링이었음**: 5단계가 각자 1분마다 변경을 확인하며 돌아, 단계 간 선후 관계·중복·누락을 매번 방어해야 했고 DB 조회도 잦았음.
- **OOM 진단이 틀렸음**: 원인은 Tasklet이 아니라 **SQL로 끝낼 수 있는 단순 합산을 애플리케이션 메모리로 끌고 온 구조**였음. Offset → Keyset 전환은 잘못된 진단 위에서 이뤄진 증상 대응이었음.
</br>

### **재구현 방향**
- 예매와 **같은 트랜잭션에서 건별 정산을 즉시 생성**해 '유사 실시간' 배치 자체를 제거.
- 남은 집계 배치는 **Tasklet + DB 집계가 Chunk보다 적합한지 동일 조건에서 실측 비교**하여 결정.

</br>

---

## 🔄 기존 vs 재설계

| 항목 | 기존 (팀 프로젝트) | 재설계 |
|------|------|------|
| 건별 정산 생성 | 1분 배치가 예매 내역을 스캔해 생성 | **예매 트랜잭션에서 즉시 생성** (지연 0) |
| 배치 주기 | 5단계 각각 **1분마다** | 일간 **매일 00:05**, 월간 **매월 1일 00:10** |
| 집계 계층 | 건별 → 일간 → 주간 → 월간 | 건별 → 일간 → 월간 (주간 제거) |
| 배치 역할 | 실시간성 확보 + 집계 | **집계 이관만** |
| 마감 후 변경 | 집계 행 UPDATE | 집계는 불변, **ADJUSTMENT 행 추가** |
| 집계 방식 | 자바로 가져와 집계 (Chunk + Keyset) | **SQL 집계** (Tasklet `INSERT ... SELECT ... GROUP BY`) |

</br>

---

## 🏗️ 정산 아키텍처

<!-- 전체 구조도 이미지 추가 -->

```
[예매 API]  예매 생성/취소 ──같은 트랜잭션──▶ 건별 정산 생성/상태 변경 + 상태 이력 INSERT

[배치]
00:05  매일       일간 정산   1) 마감 후 취소 감지 → 일간 ADJUSTMENT (월간 마감 후면 월간 ADJUSTMENT까지)
                              2) 어제자 WAITING → 일간 NORMAL
00:10  매월 1일   월간 정산   전월 일간(NORMAL + ADJUSTMENT) 합산 → 월간 NORMAL
00:20  매일       정산 완료   공연 종료 + 3일 경과분 WAITING → COMPLETED
```

### **상태 값**
| 구분 | 값 |
|------|------|
| 예매 | `RESERVED` 예매 완료 / `CANCELED` 예매 취소(환불) |
| 건별 정산 | `WAITING` 정산 대기 / `COMPLETED` 정산 완료 / `CANCELED` 정산 대상 아님 |
| 일간·월간 타입 | `NORMAL` 정상 집계 / `ADJUSTMENT` 마감 후 취소로 인한 조정 |

### **취소 시점별 처리** (예: 7/30 예매, 8/2 공연, 8/1까지 환불 가능)
| 취소 시점 | 감지 배치 | 일간 | 월간 |
|------|------|------|------|
| 7/31 00:05 배치 전 | — | 조정 불필요 (WAITING만 집계) | — |
| 7/31 00:05 배치 후 ~ 8/1 00:05 배치 전 | 8/1 00:05 | ADJUSTMENT (7/30자) | 7월 월간 마감 전 → 정기 월간이 합산 |
| 8/1 00:05 배치 후 | 8/2 00:05 | ADJUSTMENT (7/30자) | 7월 월간 마감 후 → **월간 ADJUSTMENT** 생성 |

</br>

---

## 💡 핵심 설계 결정
- 🎫 **건별 정산 즉시 생성**: 예매와 1:1로 같은 트랜잭션에서 생성. 배치가 예매를 다시 스캔하지 않음.
- 📝 **상태 변경 + 이력을 한 트랜잭션에서**: 현재 상태 UPDATE와 append-only 상태 이력 INSERT를 함께 처리. 이력은 수정하지 않음.
- 🔒 **마감된 집계는 불변**: 마감 후 취소는 UPDATE가 아닌 `ADJUSTMENT` 새 행(음수 금액)으로 기록. `settlement_date`는 원래 일자를 유지하고 실제 반영 시각은 별도 컬럼에 남겨, 언제 무엇이 반영됐는지 데이터만으로 재구성 가능.
- 🔍 **변경 감지는 `entry_updated_at` 한 컬럼으로**: 이력 테이블을 스캔하지 않고, 금액에 영향이 있는 `CANCELED`만 조정 대상으로 한정.
- ⏱️ **배치 기준점 `(lastProcessedAt, batchStartedAt)`**: 범위를 '마지막 처리 시각 ~ 잡 시작 시각'으로 고정해 실행 중 변경분의 이중 처리·누락을 방지.
- 🔗 **배치 실행 순서 보장**: 조정 감지 → 신규 집계 → 월간 → 완료 전환 순서가 바뀌면 이중 차감·누락이 생기므로, 단일 스레드 스케줄러로 순서를 구조적으로 보장.
- 💵 **수수료율 스냅샷**: 건별 정산 생성 시점의 수수료율을 저장해 요율이 바뀌어도 과거 정산은 그대로 유지.

</br>

---

# 🚀 성능 비교
> 기존 프로젝트에서 OOM의 원인을 Tasklet으로 오인했던 경험을 바탕으로, **Tasklet을 제대로(SQL 집계) 구현한 뒤 Chunk(Keyset)와 동일 조건에서 비교**하는 것을 목표로 했습니다.

| 측정 환경 | 값 |
|------|------|
| DB | PostgreSQL 17.6 (Docker) |
| 데이터 | 과거 **1억 건** + 타겟 날짜 300만 건 (집계 대상 WAITING **2,790,258건**) |
| 집계 결과 | (판매자, 공연) 그룹 **300개** |
| 측정 도구 | `EXPLAIN (ANALYZE, BUFFERS)`, `pg_stat_statements`, `BATCH_STEP_EXECUTION`, `pg_stat_user_tables` |

</br>

## 1. **Tasklet 인덱스 적용**
### **문제**
인덱스 없이 Tasklet 집계 쿼리를 10회 실행한 결과 평균 **105.9초** 소요. 실행 계획 분석 결과 300만 건을 찾기 위해 **1억 300만 행을 순차 스캔(Seq Scan)한 뒤 1억 행을 Filter로 버리는 것**이 전체 시간의 94%를 차지함.
</br>
</br>

### **해결과정**
- **(1) 측정 전 정비**</br>
  - 날짜 캐스팅 비교(`::date =`)를 범위 조건으로 변경해 인덱스를 탈 수 있게 함.
  - 대량 적재 후 플래너 추정이 어긋나(1행 vs 실제 10만 행) 통계 타깃을 늘리고 `ANALYZE` 수행.
  - `random_page_cost`, `shared_buffers` 등 HDD 기준 기본값을 로컬 환경에 맞게 조정.

- **(2) `(status_id, entry_created_at)` 복합 인덱스 적용**</br>
  - 문제: 디스크에서 약 210만 블록(약 16GB)을 읽느라 순차 스캔 시간의 90%가 I/O 대기. `shared_buffers`를 늘려도 대량 스캔은 링 버퍼를 사용해 캐시 효과가 없음.
  - 해결: 조건 컬럼으로 복합 인덱스를 생성해 필요한 행만 읽도록 변경.
  - 결과: 읽는 블록 수가 약 28배 줄고, 입력이 줄자 플래너가 정렬이 필요 없는 HashAggregate를 선택해 디스크 정렬도 사라짐.

| 실행 계획 | 인덱스 없음 | 인덱스 적용 |
|------|------|------|
| 스캔 | Seq Scan **120.2초** | Index Scan **0.43초** |
| 읽은 블록 | 2,102,784 (약 16GB) | 74,525 (약 582MB) |
| 집계 | Sort(디스크 267MB, 약 6.4초) + GroupAggregate | HashAggregate(메모리 657kB, 약 0.56초) |

### **성과**
- 10회 평균 실행 시간 **105.9초 → 1.11초** (약 95배 단축).

</br>

## 2. **Tasklet vs Chunk(Keyset) 비교**
### **문제**
기존 프로젝트의 비교는 "잘못 구현한 Tasklet vs 페이징"이라 공정하지 않았음. Chunk 방식도 최선의 상태로 구현한 뒤 동일 인덱스·동일 데이터에서 비교해야 결론이 성립함.
</br>
</br>

### **해결과정**
- **(1) Keyset 결함 ① 첫 페이지 전체 스캔**</br>
  - 문제: `lastId = 0`에서 시작해 첫 페이지가 과거 1억 건을 훑은 뒤에야 대상 행에 도달. 필터 축(날짜)과 페이징 축(id)이 달라서 생긴 문제.
  - 해결: Reader `open()`에서 대상 날짜의 `MIN(id)`를 1회 조회해 시작점으로 사용.
  - 결과: 페이지 쿼리가 시작점에서 바로 읽어 페이지당 약 13ms.

- **(2) Keyset 결함 ② Writer N+1**</br>
  - 문제: 그룹마다 개별 UPSERT를 호출해 DB 왕복 167,577회 발생. 서버 실행은 0.04ms인데 왕복 1회에 약 0.3ms가 듦.
  - 해결: `batchUpdate`로 청크당 왕복 1회로 축소.
  - 결과: Step 소요 시간 126.6초 → 72.4초. 단, UPSERT 실행 횟수(167,577회)는 그대로이며 이는 청크 단위로만 집계할 수 있는 Chunk 모델의 구조적 한계임.

| 항목 | Tasklet | Keyset | 차이 |
|------|------|------|------|
| **Step 소요 시간** | **1,222.5ms** | 72,407.6ms | **59.2배** |
| DB 시간 | 1,154.7ms | 22,309.3ms | 19.3배 |
| **자바 측 비용** | **67.8ms** | 50,098.3ms | **739배** |
| 쿼리 호출 / 커밋 | 1 / 1 | 168,138 / 559 | — |
| JVM에 들어온 행 | **0** | 2,790,258 | — |
| 집계 테이블 행 갱신 | **0** | 167,277 | — |
| 결과 행 | 300 | 300 | 동일 |

### **성과**
- 동일 조건에서 Tasklet이 **59.2배 빠르고**, 원본 행이 DB 밖으로 나오지 않아 JVM 통과 행 0건.
- 자바 측 비용이 Tasklet은 데이터량과 무관한 **고정비(O(1))**, Keyset은 **행당 약 0.018ms(O(n))** 라 데이터가 늘수록 격차가 더 벌어짐.
- 집계는 row마다 개별 로직이 필요 없는 단순 합산이므로 **Tasklet + SQL 집계를 최종 채택**.
- Keyset의 강점(짧은 트랜잭션)은 필요 시 id 범위 파티셔닝으로 Tasklet에도 적용 가능하다고 판단함.

</br>

---

## 📋 향후 과제
- 판매자 대시보드 조회 API (일간·월간 기간 조회)
- 오늘치 실시간 합계: Redis 증분 집계(커밋 후 `HINCRBY`) + 익일 일간 배치로 교정
- id 범위 파티셔닝을 통한 Tasklet 병렬 처리

---

## 📂 레포지토리
🔗 [기존 팀 프로젝트 Repository](https://github.com/GOORM-HIGH/tickle-backend)
