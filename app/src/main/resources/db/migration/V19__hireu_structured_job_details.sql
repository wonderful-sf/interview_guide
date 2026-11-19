ALTER TABLE hireu_jobs
    ADD COLUMN employment_type VARCHAR(16) NOT NULL DEFAULT 'FULL_TIME',
    ADD COLUMN city VARCHAR(120),
    ADD COLUMN salary_negotiable BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN salary_min NUMERIC(12, 2),
    ADD COLUMN salary_max NUMERIC(12, 2),
    ADD COLUMN experience_level VARCHAR(32),
    ADD COLUMN education_level VARCHAR(32),
    ADD COLUMN skill_tags JSONB NOT NULL DEFAULT '[]'::jsonb;

WITH legacy_ranges AS (
    SELECT id,
           regexp_match(
               regexp_replace(lower(COALESCE(salary, '')), '[[:space:],]', '', 'g'),
               '([0-9]+(?:[.][0-9]+)?)(万|w|k)?[-~至到]([0-9]+(?:[.][0-9]+)?)(万|w|k)?'
           ) AS parts
    FROM hireu_jobs
),
legacy_units AS (
    SELECT id,
           parts,
           COALESCE(NULLIF(parts[2], ''),
                    CASE WHEN NULLIF(parts[4], '') IS NOT NULL
                                   AND NULLIF(parts[1], '')::numeric < 1000
                         THEN parts[4] END) AS min_unit,
           COALESCE(NULLIF(parts[4], ''),
                    CASE WHEN NULLIF(parts[2], '') IS NOT NULL
                                   AND NULLIF(parts[3], '')::numeric < 1000
                         THEN parts[2] END) AS max_unit
    FROM legacy_ranges
),
legacy_amounts AS (
    SELECT id,
           NULLIF(parts[1], '')::numeric
               * CASE lower(min_unit) WHEN '万' THEN 10000 WHEN 'w' THEN 10000 WHEN 'k' THEN 1000 ELSE 1 END AS min_amount,
           NULLIF(parts[3], '')::numeric
               * CASE lower(max_unit) WHEN '万' THEN 10000 WHEN 'w' THEN 10000 WHEN 'k' THEN 1000 ELSE 1 END AS max_amount
    FROM legacy_units
)
UPDATE hireu_jobs AS job
SET city = job.location,
    skill_tags = CASE
        WHEN NULLIF(BTRIM(job.category), '') IS NULL THEN '[]'::jsonb
        ELSE jsonb_build_array(BTRIM(job.category))
    END,
    salary_min = CASE
        WHEN amounts.min_amount > 0 AND amounts.max_amount >= amounts.min_amount THEN amounts.min_amount
        ELSE NULL
    END,
    salary_max = CASE
        WHEN amounts.min_amount > 0 AND amounts.max_amount >= amounts.min_amount THEN amounts.max_amount
        ELSE NULL
    END,
    salary_negotiable = CASE
        WHEN amounts.min_amount > 0 AND amounts.max_amount >= amounts.min_amount THEN FALSE
        ELSE TRUE
    END,
    experience_level = CASE
        WHEN regexp_replace(lower(BTRIM(COALESCE(job.experience, ''))), '[[:space:]]', '', 'g')
                IN ('应届', '应届生', '毕业生') THEN 'FRESH_GRADUATE'
        WHEN regexp_replace(lower(BTRIM(COALESCE(job.experience, ''))), '[[:space:]]', '', 'g')
                IN ('1-3年', '1~3年', '1～3年', '1至3年', '1到3年', '3年', '3') THEN 'ONE_TO_THREE_YEARS'
        WHEN regexp_replace(lower(BTRIM(COALESCE(job.experience, ''))), '[[:space:]]', '', 'g')
                IN ('3-5年', '3~5年', '3～5年', '3至5年', '3到5年', '5年') THEN 'THREE_TO_FIVE_YEARS'
        WHEN regexp_replace(lower(BTRIM(COALESCE(job.experience, ''))), '[[:space:]]', '', 'g')
                IN ('5-10年', '5~10年', '5～10年', '5至10年', '5到10年', '10年') THEN 'FIVE_TO_TEN_YEARS'
        WHEN regexp_replace(lower(BTRIM(COALESCE(job.experience, ''))), '[[:space:]]', '', 'g')
                IN ('10年以上', '10年+', '10年以上经验') THEN 'OVER_TEN_YEARS'
        ELSE 'UNLIMITED'
    END,
    education_level = CASE
        WHEN BTRIM(COALESCE(job.education, '')) IN ('高中', '中专', '高中/中专', '高中或中专') THEN 'HIGH_SCHOOL_OR_TECHNICAL'
        WHEN BTRIM(COALESCE(job.education, '')) IN ('大专', '专科') THEN 'COLLEGE'
        WHEN BTRIM(COALESCE(job.education, '')) IN ('本科', '学士') THEN 'BACHELOR'
        WHEN BTRIM(COALESCE(job.education, '')) IN ('硕士', '研究生') THEN 'MASTER'
        WHEN BTRIM(COALESCE(job.education, '')) IN ('博士', '博士研究生') THEN 'DOCTORATE'
        ELSE 'UNLIMITED'
    END
FROM legacy_amounts AS amounts
WHERE amounts.id = job.id;

ALTER TABLE hireu_jobs
    ALTER COLUMN city SET NOT NULL,
    ALTER COLUMN experience_level SET NOT NULL,
    ALTER COLUMN education_level SET NOT NULL,
    ADD CONSTRAINT ck_hireu_jobs_employment_type
        CHECK (employment_type IN ('FULL_TIME', 'INTERNSHIP')),
    ADD CONSTRAINT ck_hireu_jobs_salary_range
        CHECK (
            (salary_negotiable AND salary_min IS NULL AND salary_max IS NULL)
            OR
            (NOT salary_negotiable AND salary_min IS NOT NULL AND salary_max IS NOT NULL
                AND salary_min > 0 AND salary_max >= salary_min)
        ),
    ADD CONSTRAINT ck_hireu_jobs_experience_level
        CHECK (experience_level IN (
            'UNLIMITED', 'FRESH_GRADUATE', 'ONE_TO_THREE_YEARS',
            'THREE_TO_FIVE_YEARS', 'FIVE_TO_TEN_YEARS', 'OVER_TEN_YEARS'
        )),
    ADD CONSTRAINT ck_hireu_jobs_education_level
        CHECK (education_level IN (
            'UNLIMITED', 'HIGH_SCHOOL_OR_TECHNICAL', 'COLLEGE',
            'BACHELOR', 'MASTER', 'DOCTORATE'
        )),
    ADD CONSTRAINT ck_hireu_jobs_skill_tags_array
        CHECK (jsonb_typeof(skill_tags) = 'array');

CREATE INDEX idx_hireu_jobs_published_employment_city
    ON hireu_jobs (employment_type, city, created_at DESC)
    WHERE status = 'PUBLISHED';
