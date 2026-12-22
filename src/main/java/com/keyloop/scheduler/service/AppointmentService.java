package com.keyloop.scheduler.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.model.AppointmentDetails;
import com.keyloop.scheduler.repository.AppointmentRepository;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/** Reads appointments. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@Service
@Transactional(readOnly = true)
public class AppointmentService {

    private final AppointmentRepository appointments;

    public AppointmentDetails getDetails(UUID id) {
        return appointments.findDetails(id).orElseThrow(() -> new ResourceNotFoundException("Appointment", id));
    }
}
