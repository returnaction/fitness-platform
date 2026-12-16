"""032. Пересчёт на стабильном синтетическом наборе LOCAL после доставки решений."""

import json
from uuid import UUID


def compare(challenge, moderation, *, train, holdout):
    """Два независимых чтения стенда. Вход — текущие разрешения, выход — только агрегаты."""
    train = {UUID(str(item)) for item in train}
    holdout = {UUID(str(item)) for item in holdout}
    if train & holdout:
        raise ValueError("Одна отправка не может быть в обеих частях")
    if not train and not holdout:
        return {}

    # На каждую отправку одно разрешение Challenge. ACK возможен и без применения.
    allowed = ",".join(f"'{item}'" for item in sorted(train | holdout))
    applied = challenge(f"""
        SELECT a.submission_id, a.decision_id, a.admission_id, a.admission_version
          FROM challenge_proof_authorizations a
          JOIN participant_task_states s ON (s.participant_id, s.task_id) = (a.participant_id, a.task_id)
         WHERE a.submission_id IN ({allowed}) AND a.admission_state = 'ADMITTED'
           AND a.decision_id IS NOT NULL AND s.status IN ('COMPLETED', 'FAILED')
    """)
    if not applied:
        return {}

    # Кортежи содержат только UUID, номер версии и принадлежность к проверочной части.
    confirmed = []
    for line in applied.splitlines():
        submission, decision, admission, version = line.split("|")
        confirmed.append(f"('{UUID(submission)}'::uuid, '{UUID(decision)}'::uuid, "
                         f"'{UUID(admission)}'::uuid, {int(version)}, {UUID(submission) in holdout})")

    # UNIQUE по отправке и версии допуска, один guard и одно решение на дело.
    # NULL у массива не даёт слагаемых, в том числе при NOT_RECOGNIZED.
    totals = moderation(f"""
        WITH confirmed(submission_id, decision_id, admission_id, admission_version, holdout) AS (
            VALUES {",".join(confirmed)}
        ), examples AS (
            SELECT c.counter_version, f.holdout, c.ai_status, c.candidate_counts AS counts,
                   (d.observed->>'value')::numeric AS actual
              FROM confirmed f
              JOIN moderation_admission_guards g ON g.submission_id = f.submission_id
               AND g.admission_id = f.admission_id AND g.highest_version = f.admission_version
              JOIN moderation_review_cases c ON c.submission_id = f.submission_id
               AND c.admission_id = f.admission_id AND c.admission_version = f.admission_version
              JOIN moderation_review_decisions d ON d.case_id = c.id AND d.id = f.decision_id
             WHERE g.state = 'ADMITTED' AND c.state = 'DECIDED'
               AND c.ai_status IN ('SUCCESS', 'NOT_RECOGNIZED')
               AND d.verdict <> 'REJECT_UNSUITABLE_CONTENT'
               AND coalesce(d.reason, '') NOT IN ('Другое упражнение', 'Другой вариант')
               AND d.observed @> '{{"exerciseId":2,"variationId":2,"unit":"REP"}}'
               AND d.observed->>'value' IS NOT NULL
        )
        SELECT json_build_array(counter_version, holdout, count(*),
                   count(*) FILTER (WHERE ai_status = 'NOT_RECOGNIZED'), count(counts),
                   sum(abs(counts[1] - actual)), sum(abs(counts[2] - actual)), sum(abs(counts[3] - actual)))
          FROM examples GROUP BY counter_version, holdout ORDER BY counter_version, holdout
    """)
    by_version = {}
    for line in totals.splitlines():
        version, test, total, misses, scored, *errors = json.loads(line)
        parts = by_version.setdefault(version, {})
        parts["holdout" if test else "train"] = {
            "total": total, "misses": misses, "scored": scored, "errors": errors if scored else None,
        }
    return {version: summarize(parts) for version, parts in by_version.items()}


def summarize(parts):
    """Выбирает по обучающей части. Нумерация с единицы, как в массиве PostgreSQL."""
    total = sum(part["total"] for part in parts.values())
    misses = sum(part["misses"] for part in parts.values())
    train = parts.get("train", {}).get("errors")
    holdout = parts.get("holdout", {}).get("errors")
    best = train.index(min(train)) if train else None
    return {
        **parts,
        "missRate": misses / total,
        "bestPosition": best + 1 if best is not None else None,
        "improvedOnHoldout": holdout[best] < holdout[0] if best is not None and holdout else None,
    }
