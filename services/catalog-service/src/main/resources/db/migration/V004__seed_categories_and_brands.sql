-- Approved categories and brands with fixed identifiers. Brand names are invented,
-- except "On", which tests a brand that is also an English stop word.

INSERT INTO category (id, parent_id, name) VALUES
    ('8286b931-30cc-4a65-9cb7-1b1b781ea176', NULL, 'Footwear'),
    ('9db4bd4f-5a1e-4f53-b92e-8774ad6e4904', NULL, 'Clothing'),
    ('364b4067-5f4b-4837-8b83-5275bc836fe8', NULL, 'Bags'),
    ('503f3836-feb0-4ef0-8d6b-985de33fa482', NULL, 'Mobile Phones'),
    ('0643f808-36fd-469b-820c-9cc45ae14402', NULL, 'Home Electronics'),
    ('9e0b58b8-f2aa-439d-b5ac-352afcbbb621', NULL, 'Home and Kitchen');

INSERT INTO category (id, parent_id, name) VALUES
    ('c06d9ed6-c9bb-4167-8b88-bc671d7d6885', '8286b931-30cc-4a65-9cb7-1b1b781ea176', 'Running'),
    ('99ec387e-4122-4cb6-8275-41dba9214760', '8286b931-30cc-4a65-9cb7-1b1b781ea176', 'Casual'),
    ('ab54d159-b7cf-43e0-a287-35ee8cbe3721', '9db4bd4f-5a1e-4f53-b92e-8774ad6e4904', 'Shirts'),
    ('03eacfc5-0a69-49e6-a50f-77faf24495a8', '9db4bd4f-5a1e-4f53-b92e-8774ad6e4904', 'Jackets'),
    ('a3eeb06f-6992-4b3b-8a31-1d04863e775a', '503f3836-feb0-4ef0-8d6b-985de33fa482', 'Smartphones'),
    ('b5f9d812-70bb-4bdf-b91f-e38d41dbb57e', '503f3836-feb0-4ef0-8d6b-985de33fa482', 'Phone Accessories'),
    ('ffcda1e8-5b1b-41c0-9fe8-15945c178bb6', '0643f808-36fd-469b-820c-9cc45ae14402', 'Televisions'),
    ('80ee7c85-38a6-4326-bda9-619bb70d53ac', '0643f808-36fd-469b-820c-9cc45ae14402', 'Audio'),
    ('d8273de0-2b8f-41a5-89ad-34ac6cd2b97c', '9e0b58b8-f2aa-439d-b5ac-352afcbbb621', 'Cookware'),
    ('f19ad766-5d64-4621-bedb-1ed2da6f75e7', '9e0b58b8-f2aa-439d-b5ac-352afcbbb621', 'Storage');

INSERT INTO brand (id, name) VALUES
    ('37a75c04-777c-4785-8db6-7723773408bc', 'Stridewell'),
    ('c3325565-f7c9-4d3c-afcf-f115dca9d554', 'On'),
    ('b44e89a5-1ee4-4370-8273-82e10acc1c96', 'Northtrail'),
    ('76598116-a1cb-4a10-a425-d003c60fe079', 'Urban Loom'),
    ('48832429-51e8-4301-9c97-6279210ace80', 'Zentriq'),
    ('2477663d-95eb-44ad-afa1-353c7031500b', 'Novacell'),
    ('ae524e78-71d1-4a07-8245-32bde02cc406', 'Lumora'),
    ('cd70aa96-869f-48f1-b863-d712d77a886a', 'Echovale'),
    ('85e49b4a-d305-4f0e-9b16-a5a3789318c6', 'Hearthline');
