-- Demo / test seed data. Two dealerships in different time zones (Asia/Ho_Chi_Minh is +07:00,
-- Asia/Kolkata is +05:30) so that local-time alignment and working hours are exercised (A5, A6, A7).

INSERT INTO bay_type (code, name) VALUES ('GENERAL', 'General bay'), ('ALIGNMENT', 'Alignment bay');

INSERT INTO service_type (code, name, duration_minutes, buffer_minutes, required_bay_type_id) VALUES
  ('OIL_CHANGE',      'Oil change',      45, 0,  (SELECT id FROM bay_type WHERE code = 'GENERAL')),
  ('FULL_SERVICE',    'Full service',    90, 15, (SELECT id FROM bay_type WHERE code = 'GENERAL')),
  ('WHEEL_ALIGNMENT', 'Wheel alignment', 60, 15, (SELECT id FROM bay_type WHERE code = 'ALIGNMENT'));

INSERT INTO dealership (name, time_zone) VALUES
  ('Keyloop Saigon Motors', 'Asia/Ho_Chi_Minh'),
  ('Keyloop Mumbai Motors', 'Asia/Kolkata');

-- Saigon: Mon-Sat 08:00-17:00. Mumbai: Mon-Fri 09:00-18:00.
INSERT INTO dealership_working_hours (dealership_id, day_of_week, open_time, close_time)
SELECT d.id, dow, TIME '08:00', TIME '17:00'
FROM dealership d, generate_series(1, 6) AS dow WHERE d.name = 'Keyloop Saigon Motors';
INSERT INTO dealership_working_hours (dealership_id, day_of_week, open_time, close_time)
SELECT d.id, dow, TIME '09:00', TIME '18:00'
FROM dealership d, generate_series(1, 5) AS dow WHERE d.name = 'Keyloop Mumbai Motors';

INSERT INTO service_bay (dealership_id, bay_type_id, name)
SELECT d.id, b.id, v.bay_name
FROM (VALUES ('Keyloop Saigon Motors', 'GENERAL',   'Bay 1'),
             ('Keyloop Saigon Motors', 'GENERAL',   'Bay 2'),
             ('Keyloop Saigon Motors', 'GENERAL',   'Bay 3'),
             ('Keyloop Saigon Motors', 'ALIGNMENT', 'Bay 4'),
             ('Keyloop Mumbai Motors', 'GENERAL',   'Bay 1'),
             ('Keyloop Mumbai Motors', 'ALIGNMENT', 'Bay 2')) AS v(dealer, bay_type, bay_name)
JOIN dealership d ON d.name = v.dealer
JOIN bay_type b   ON b.code = v.bay_type;

INSERT INTO technician (dealership_id, full_name)
SELECT d.id, v.tech
FROM (VALUES ('Keyloop Saigon Motors', 'Tran Van An'),
             ('Keyloop Saigon Motors', 'Le Thi Binh'),
             ('Keyloop Saigon Motors', 'Pham Van Cuong'),
             ('Keyloop Saigon Motors', 'Hoang Thi Dung'),
             ('Keyloop Mumbai Motors', 'Rahul Sharma'),
             ('Keyloop Mumbai Motors', 'Priya Patel')) AS v(dealer, tech)
JOIN dealership d ON d.name = v.dealer;

INSERT INTO technician_qualification (technician_id, service_type_id)
SELECT t.id, s.id
FROM (VALUES ('Tran Van An',    'OIL_CHANGE'), ('Tran Van An',    'FULL_SERVICE'), ('Tran Van An',    'WHEEL_ALIGNMENT'),
             ('Le Thi Binh',    'OIL_CHANGE'), ('Le Thi Binh',    'FULL_SERVICE'),
             ('Pham Van Cuong', 'OIL_CHANGE'), ('Pham Van Cuong', 'FULL_SERVICE'),
             ('Hoang Thi Dung', 'OIL_CHANGE'), ('Hoang Thi Dung', 'WHEEL_ALIGNMENT'),
             ('Rahul Sharma',   'OIL_CHANGE'), ('Rahul Sharma',   'FULL_SERVICE'),
             ('Priya Patel',    'OIL_CHANGE'), ('Priya Patel',    'FULL_SERVICE'), ('Priya Patel', 'WHEEL_ALIGNMENT'))
     AS v(tech, service)
JOIN technician t   ON t.full_name = v.tech
JOIN service_type s ON s.code = v.service;

INSERT INTO customer (full_name, email, phone) VALUES
  ('Nguyen Van A',  'nguyen.van.a@example.com', '+84900000001'),
  ('Tran Thi B',    'tran.thi.b@example.com',   '+84900000002'),
  ('Anil Kumar',    'anil.kumar@example.com',   '+919000000003');

INSERT INTO vehicle (customer_id, vin, make, model, model_year)
SELECT c.id, v.vin, v.make, v.model, v.yr
FROM (VALUES ('nguyen.van.a@example.com', '1HGCM82633A004352', 'Honda',      'Accord', 2018),
             ('nguyen.van.a@example.com', 'JTDKB20U793012345', 'Toyota',     'Prius',  2019),
             ('tran.thi.b@example.com',   'WVWZZZ1JZXW000001', 'Volkswagen', 'Golf',   2020),
             ('anil.kumar@example.com',   '5YJSA1E26HF000001', 'Tesla',      'Model S', 2021)) AS v(email, vin, make, model, yr)
JOIN customer c ON c.email = v.email;
